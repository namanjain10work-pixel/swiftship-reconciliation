package ship;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.*;
import java.util.*;
import java.util.stream.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest(properties={
    "spring.datasource.url=jdbc:h2:mem:tests;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE",
    "spring.datasource.username=sa","spring.datasource.password="})
@Transactional
class PipelineTest {
    @Autowired Dashboard dashboard;
    @Autowired Ingestion input;
    @Autowired Reconciliation recon;
    @Autowired JdbcTemplate db;

    long count(String table) {
        return db.queryForObject("select count(*) from "+table+" where wid='seed'",Long.class);
    }

    @Test void reloadAndConflicts() {
        input.seed.forEach((s,rows)->input.load("seed",s,rows,false));
        assertEquals(455,count("feeds"));
        assertEquals(4,count("quarantine"));
        ObjectNode changed=(ObjectNode)input.seed.get("erp").get(0).deepCopy();
        changed.put("carrier","New");
        input.load("seed","erp",List.of(changed),false);
        assertEquals(5,count("quarantine"));
        assertEquals(455,count("feeds"));
    }

    @Test void parsing() {
        ObjectNode row=input.mapper.createObjectNode().put("amount","EUR 211.82").put("due","31/11/2026 16:00");
        assertEquals(23300,input.money(row,"amount"));
        assertEquals(120,input.money(row.put("amount","1,20 USD"),"amount"));
        assertThrows(IllegalArgumentException.class,()->input.time(row,"due"));
        assertThrows(IllegalArgumentException.class,()->input.money(row.put("amount","??"),"amount"));
        assertEquals("2026-11-30T16:00:00Z",input.time(row.put("due","2026-11-30T18:00:00+02:00"),"due"));
    }

    @Test void thresholdBoundaries() {
        ObjectNode o=input.mapper.createObjectNode().put("id","A").put("carrier","Z").put("tier","Standard")
                .put("state","Active").put("rate","10").put("value","100").put("due",Ingestion.CLOSE.toString());
        ObjectNode e=input.mapper.createObjectNode().put("id","E").put("order","A")
                .put("at","2026-11-28T23:59:59Z").put("status","InTransit");
        ObjectNode b=input.mapper.createObjectNode().put("id","B").put("order","A")
                .put("at",Ingestion.CLOSE.toString()).put("carrier","Z").put("amount","10.50");
        for(String w:List.of("equal","over")) {
            if(w.equals("over")) {
                e.put("at","2026-11-28T23:59:58Z");
                b.put("amount","10.51");
            }
            input.load(w,"erp",List.of(o),true);
            input.load(w,"tracking",List.of(e),true);
            input.load(w,"billing",List.of(b),true);
            recon.rebuild(w,recon.group(w));
        }
        assertEquals(0,db.queryForObject("select count(*) from findings where wid='equal'",Integer.class));
        assertEquals(List.of(51L,7500L),db.queryForList("select impact from findings where wid='over' order by impact",Long.class));
    }

    @Test void totalsAndActions() {
        var groups=recon.group("seed");
        var d=dashboard.report("seed",input.mapper.createObjectNode(),groups);
        assertEquals(2308940L,d.get("total"));
        assertEquals(63,count("findings"));
        assertEquals(26L,d.get("breaches"));
        assertEquals(23L,d.get("over"));
        assertEquals(77L,d.get("active"));
        assertEquals(703820L,dashboard.report("seed",input.mapper.createObjectNode().put("carrier","Atlas"),groups).get("total"));
        assertEquals(List.of(0L,0L,0L,27200L),db.queryForList(
            "select impact from findings where wid='seed' and category='Orphan or conflict' order by impact",Long.class));
        assertEquals(List.of(18500L,71700L),db.queryForList(
            "select impact from findings where wid='seed' and oid='SS-7124' order by impact",Long.class));
    }

    @Test void replayAndIsolation() {
        dashboard.reset("review");
        dashboard.simulate("review");
        long id=db.queryForObject("select min(qid) from quarantine where wid='review' and raw like '%promised_at%'",Long.class);
        ObjectNode row=(ObjectNode)input.read(db.queryForObject("select raw from quarantine where qid=?",String.class,id));
        ObjectNode req=input.mapper.createObjectNode().put("qid",id);
        req.set("row",row);
        assertThrows(IllegalArgumentException.class,()->dashboard.repair("review",req));
        row.set("due",row.remove("promised_at"));
        dashboard.repair("review",req);
        assertThrows(IllegalArgumentException.class,()->dashboard.repair("review",req));
        recon.rebuild("review",recon.group("review"));
        assertEquals(2392940L,db.queryForObject("select sum(impact) from findings where wid='review'",Long.class));
        assertEquals(0,count("audit"));
    }

    String usd(long cents) {
        return String.format(Locale.US,"$%,.2f",java.math.BigDecimal.valueOf(cents,2));
    }

    @Test void verifyFindings() throws Exception {
        String doc=Files.readString(Path.of("FINDINGS.md")).replace("\r","");
        var groups=recon.group("seed");
        for(String label:List.of("carrier","category","fix")) {
            db.query("select "+label+",sum(impact) from findings where wid='seed' group by "+label,
                rs->{assertTrue(doc.contains(rs.getString(1)+" — "+usd(rs.getLong(2))));});
        }
        long opportunity=db.queryForObject("""
            select cast(round(sum(v)*0.25,0) as bigint) from
            (select sum(impact) v from findings where wid='seed' group by fix order by v desc limit 3) t
            """,Long.class);
        assertTrue(doc.contains(usd(opportunity)));
        var top=db.queryForList("select oid,rid,impact from findings where wid='seed' order by impact desc limit 3");
        for(var row:top) {
            String id=row.get("oid").toString();
            var g=groups.get(id);
            var b=g.billing.get(0);
            String section=doc.split("### "+id)[1].split("##")[0];
            for(String fact:List.of(b.get("id").asText(),b.get("at").asText(),g.erp.get("due").asText(),
                    g.tracking.get(g.tracking.size()-1).get("at").asText(),usd(b.get("amount").asLong()),
                    usd(g.erp.get("rate").asLong()),usd((Long)row.get("impact")))) assertTrue(section.contains(fact));
        }
        var first=top.get(0);
        String id=first.get("oid").toString();
        var g=groups.get(id);
        var b=g.billing.get(0);
        String bill=b.path("id").asText();
        String customer=db.queryForObject("""
            select oid from findings where wid='seed' and category='SLA breach' and why like 'Delivered %'
            order by impact desc,oid limit 1
            """,String.class);
        var h=groups.get(customer);
        String expected="""
            Subject: Rate dispute for %s / %s

            Hello %s billing team,

            Your invoice %s dated %s charges %s for %s. Our agreed rate is %s. Please send a corrected invoice or documentation supporting the extra %s within two business days. We will hold the disputed portion pending review.

            Thank you,
            SwiftShip Accounts Payable

            ## Customer email

            Subject: Delivery update for %s

            Hello,

            We’re sorry your shipment %s arrived late. We promised delivery by %s and recorded delivery at %s. We’ll check the delivery receipt with %s and confirm any service credit within two business days. Please reply if the delivery time looks wrong.

            SwiftShip Customer Operations
            """.formatted(bill,id,g.erp.get("carrier").asText(),bill,b.get("at").asText(),usd(b.get("amount").asLong()),
                    id,usd(g.erp.get("rate").asLong()),usd((Long)first.get("impact")),customer,customer,
                    h.erp.get("due").asText(),h.tracking.get(h.tracking.size()-1).get("at").asText(),h.erp.get("carrier").asText());
        assertEquals(expected,doc.split("## Carrier email\n\n")[1].replace("  \n","\n"));
    }
}
