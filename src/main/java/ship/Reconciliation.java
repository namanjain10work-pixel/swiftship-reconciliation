package ship;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
class Reconciliation {
    static final List<String> TYPES=List.of("Billing overcharge","SLA breach","Stalled shipment","Orphan or conflict");
    final JdbcTemplate db;
    final Ingestion input;
    final String impact;

    Reconciliation(JdbcTemplate db, Ingestion input) throws IOException {
        this.db=db;
        this.input=input;
        impact=new ClassPathResource("impact.sql").getContentAsString(StandardCharsets.UTF_8);
    }

    static class Shipment {
        public JsonNode erp;
        public List<JsonNode> tracking=new ArrayList<>(), billing=new ArrayList<>();
    }

    Map<String,Shipment> group(String w) {
        Map<String,Shipment> groups=new TreeMap<>();
        db.query("select source,normalized from feeds where wid=?",rs->{
            JsonNode r=input.read(rs.getString(2));
            String id=r.path("order").asText(r.path("id").asText());
            Shipment g=groups.computeIfAbsent(id,k->new Shipment());
            switch(rs.getString(1)) {
                case "erp" -> g.erp=r;
                case "tracking" -> g.tracking.add(r);
                case "billing" -> g.billing.add(r);
            }
        },w);
        Comparator<JsonNode> byTime=Comparator.comparing(Reconciliation::at).thenComparing(r->r.path("id").asText());
        for(Shipment g:groups.values()) {
            g.tracking.sort(byTime);
            g.billing.sort(byTime);
        }
        return groups;
    }

    static Instant at(JsonNode r) { return Instant.parse(r.path("at").asText()); }
    static boolean delivered(JsonNode r) { return r.path("status").asText().equals("Delivered"); }

    // Each candidate supplies the facts. SQL chooses the cents at risk.
    static class Candidates {
        final String w,id;
        final JsonNode order;
        final List<Object[]> batch;
        boolean late;

        Candidates(String w,String id,JsonNode order,List<Object[]> batch) {
            this.w=w; this.id=id; this.order=order; this.batch=batch;
        }

        void add(int type,String rule,JsonNode record,String why,String fix) {
            String tier=order.path("tier").asText("Unknown");
            String carrier=order.path("carrier").asText("Unknown");
            String rid=record==null?"":record.path("id").asText();
            if(record!=null) carrier=record.path("carrier").asText(carrier);
            String key=id+":"+type+":"+rule+":"+rid;
            batch.add(new Object[]{w,key,id,carrier,tier,TYPES.get(type),fix,why,rid,rule,
                record==null?0L:record.path("amount").asLong(),order.path("rate").asLong(),
                order.path("value").asLong(),tier,late?1:0});
        }
    }

    void rebuild(String w,Map<String,Shipment> groups) {
        List<Object[]> batch=new ArrayList<>();
        groups.forEach((id,g)->{
            JsonNode o=g.erp==null?input.mapper.createObjectNode():g.erp;
            Candidates c=new Candidates(w,id,o,batch);
            if(g.erp==null) {
                for(JsonNode r:g.tracking) c.add(3,"ZERO",r,"No ERP order for scan "+r.path("id").asText(),"Match missing orders");
                for(JsonNode r:g.billing) c.add(3,"FULL",r,"No ERP order for bill "+r.path("id").asText(),"Match missing orders");
                return;
            }
            boolean cancelled=o.path("state").asText().equals("Cancelled");
            for(int i=0;i<g.billing.size();i++) {
                JsonNode b=g.billing.get(i);
                String bill=b.path("id").asText();
                if(cancelled) c.add(0,"FULL",b,bill+" billed a cancelled order.","Block cancelled bills");
                else if(i>0) c.add(0,"FULL",b,bill+" repeats an earlier charge on the same shipment.","Block repeat bills");
                else c.add(0,"RATE",b,bill+" exceeds the agreed rate beyond the 50-cent tolerance.","Enforce contracted rates");
            }
            if(cancelled) {
                if(!g.tracking.isEmpty()) c.add(3,"ZERO",null,"Tracking exists for a cancelled order.","Verify status");
                return;
            }
            JsonNode delivery=g.tracking.stream().filter(Reconciliation::delivered).findFirst().orElse(null);
            if(delivery!=null && g.tracking.stream().anyMatch(r->!delivered(r)&&at(r).isAfter(at(delivery))))
                c.add(3,"ZERO",null,"Movement after delivery. Confirm receipt.","Verify status");
            Instant due=Instant.parse(o.path("due").asText());
            c.late=(delivery==null?Ingestion.CLOSE:at(delivery)).isAfter(due);
            if(c.late) c.add(1,"SLA",null,(delivery==null?"Undelivered at close":"Delivered "+at(delivery))+
                ". Due "+due+". Credit based on service tier.","Prevent late delivery");
            if(delivery==null&&!g.tracking.isEmpty()) {
                Instant last=at(g.tracking.get(g.tracking.size()-1));
                if(last.isBefore(Ingestion.CLOSE.minus(Duration.ofHours(48))))
                    c.add(2,"TRACE",null,"Last scan "+last+(c.late?". Covered by SLA provision.":". Allow one trace fee."),"Trace stalled freight");
            }
        });
        db.update("delete from findings where wid=?",w);
        if(!batch.isEmpty()) db.batchUpdate(impact,batch);
    }
}
