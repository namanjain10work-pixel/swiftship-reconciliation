package ship;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.*;
import java.time.*;
import java.util.*;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.ApplicationArguments;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
public class Dashboard implements ApplicationRunner {
    final JdbcTemplate db;
    final Ingestion input;
    final Reconciliation recon;
    private volatile boolean ready;

    @org.springframework.context.event.EventListener(org.springframework.boot.context.event.ApplicationReadyEvent.class)
    public void markReady() { ready=true; }

    private void checkReady() {
        if(!ready) throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE);
    }

    Dashboard(JdbcTemplate db,Ingestion input,Reconciliation recon) {
        this.db=db; this.input=input; this.recon=recon;
    }

    @Override @Transactional
    public void run(ApplicationArguments args) {
        clear("seed");
        input.seed.forEach((s,rows)->input.load("seed",s,rows,false));
        recon.rebuild("seed",recon.group("seed"));
    }

    void clear(String w) {
        for(String table:List.of("feeds","quarantine","audit","findings"))
            db.update("delete from "+table+" where wid=?",w);
    }

    // Copy the normalized baseline in the database, without hundreds of network trips per reviewer.
    void reset(String w) {
        clear(w);
        for(String cols: List.of("feeds:source,rid,raw,normalized","quarantine:source,raw,reason",
                "findings:issue_key,oid,carrier,tier,category,fix,why,rid,impact")) {
            String[] p=cols.split(":");
            db.update("insert into "+p[0]+"(wid,"+p[1]+") select ?,"+p[1]+" from "+p[0]+" where wid='seed'",w);
        }
    }

    void log(String w,String action,String target,JsonNode evidence) {
        db.update("insert into audit(wid,stamp,action,target,evidence) values(?,?,?,?,?)",
            w,Instant.now().toString(),action,target,evidence.toString());
    }

    void simulate(String w) {
        long count=db.queryForObject("select count(*) from audit where wid=? and action='Simulated'",Long.class,w);
        if(count>=20) throw new IllegalArgumentException("Reset this demo before simulating another batch.");
        String id="DEMO-"+(count+1);
        ObjectNode erp=input.mapper.createObjectNode().put("id",id).put("carrier","Atlas")
            .put("tier","Enterprise").put("state","Active").put("value","5400")
            .put("rate","350").put("promised_at","29/11/2026 16:00");
        ObjectNode scan=input.mapper.createObjectNode().put("id","SCAN-"+id).put("order",id)
            .put("status","Delivered").put("at","30/11/2026 09:00");
        ObjectNode bill=input.mapper.createObjectNode().put("id","BILL-"+id).put("order",id)
            .put("carrier","Atlas").put("at","30/11/2026 12:00").put("amount","650");
        input.load(w,"erp",List.of(erp,erp.deepCopy().put("id",id+"B")),false);
        input.load(w,"tracking",List.of(scan,scan),false);
        input.load(w,"billing",List.of(bill),false);
        log(w,"Simulated",id,erp);
    }

    void repair(String w,JsonNode body) {
        long id=body.path("qid").asLong();
        var q=db.queryForList("select source,raw from quarantine where wid=? and qid=? and repaired is null",w,id);
        if(q.isEmpty()) throw new IllegalArgumentException("Already replayed or missing");
        JsonNode row=body.path("row");
        if(!row.isObject()||row.toString().length()>1600) throw new IllegalArgumentException("Expected one short JSON object");
        JsonNode original=input.read(q.get(0).get("raw").toString());
        if(!original.path("id").equals(row.path("id"))) throw new IllegalArgumentException("Preserve the source ID");
        input.load(w,q.get(0).get("source").toString(),List.of(row),true);
        db.update("update quarantine set repaired=? where wid=? and qid=?",row.toString(),w,id);
        ObjectNode evidence=input.mapper.createObjectNode();
        evidence.set("before",original);
        evidence.set("after",row);
        log(w,"Replayed",Long.toString(id),evidence);
    }

    @GetMapping("/health")
    public Map<String,Boolean> health() { checkReady(); return Map.of("ok",true); }

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY)
    public Map<String,String> invalid(IllegalArgumentException e) { return Map.of("detail",e.getMessage()); }

    @PostMapping(value="/api",headers="X-Swift=1",consumes="application/json")
    @Transactional
    public Map<String,Object> api(@CookieValue(value="swift",defaultValue="") String w,
                                  @RequestBody JsonNode body,HttpServletResponse response) {
        checkReady();
        if(!w.matches("[a-f0-9-]{36}") ||
           db.update("update workspaces set touched=current_timestamp where wid=?",w)==0) {
            w=UUID.randomUUID().toString();
            db.update("insert into workspaces(wid) values(?)",w);
            reset(w);
            response.addHeader("Set-Cookie","swift="+w+"; Path=/; HttpOnly; SameSite=Lax");
        }
        String op=body.path("op").asText("view");
        switch(op) {
            case "simulate" -> simulate(w);
            case "repair" -> repair(w,body);
            case "reset" -> reset(w);
            case "Approve dispute","Escalate","Mark resolved" -> {
                String key=body.path("key").asText();
                var rows=db.queryForList("select * from findings where wid=? and issue_key=?",w,key);
                if(rows.isEmpty() || (op.equals("Approve dispute") &&
                    !rows.get(0).get("category").equals(Reconciliation.TYPES.get(0))))
                    throw new IllegalArgumentException("Choose an eligible finding");
                ObjectNode evidence=input.mapper.valueToTree(rows.get(0));
                evidence.remove("wid");
                evidence.put("order",evidence.path("oid").asText());
                log(w,op,key,evidence);
            }
            case "view" -> {}
            default -> throw new IllegalArgumentException("Unknown action");
        }
        var groups=recon.group(w);
        if(op.equals("simulate")||op.equals("repair")) recon.rebuild(w,groups);
        return report(w,body,groups);
    }

    Map<String,Object> report(String w,JsonNode body,Map<String,Reconciliation.Shipment> groups) {
        Map<String,Object> out=new LinkedHashMap<>();
        out.put("groups",groups);
        out.put("types",Reconciliation.TYPES);
        out.put("carriers",db.queryForList("select distinct carrier from findings where wid=? order by carrier",String.class,w));
        var audit=db.queryForList("select stamp,action,target,evidence from audit where wid=? order by seq desc",w);
        out.put("audit",audit);
        out.put("quarantine",db.queryForList("select qid,source,raw,reason from quarantine where wid=? and repaired is null order by qid desc",w));
        String carrier=body.path("carrier").asText(""),tier=body.path("tier").asText(""),kind=body.path("kind").asText("");
        out.put("active",groups.values().stream().map(g->g.erp).filter(Objects::nonNull)
            .filter(o->o.path("state").asText().equals("Active"))
            .filter(o->carrier.isEmpty()||carrier.equals(o.path("carrier").asText()))
            .filter(o->tier.isEmpty()||tier.equals(o.path("tier").asText())).count());
        String where=" from findings where wid=? and (?='' or carrier=?) and (?='' or tier=?) and (?='' or category=?)";
        Object[] args={w,carrier,carrier,tier,tier,kind,kind};
        var rows=db.queryForList("select issue_key as \"key\",oid as \"order\",carrier,tier,category as \"type\",impact,why,fix,rid as record"+where+" order by impact desc,oid,issue_key",args);
        for(var row:rows) {
            String status=audit.stream().filter(a->row.get("key").equals(a.get("target")))
                .map(a->a.get("action").toString()).findFirst().orElse("Open");
            row.put("status",status);
        }
        out.put("rows",rows);
        out.put("breaches",rows.stream().filter(r->Reconciliation.TYPES.get(1).equals(r.get("type"))).count());
        out.put("over",rows.stream().filter(r->Reconciliation.TYPES.get(0).equals(r.get("type"))).count());
        out.put("total",db.queryForObject("select coalesce(sum(impact),0)"+where,Long.class,args));
        Map<String,Object> breakdown=new LinkedHashMap<>();
        for(String column:List.of("category","carrier","fix")) {
            Map<String,Long> amounts=new LinkedHashMap<>();
            db.query("select "+column+",sum(impact)"+where+" group by "+column+" order by 2 desc,1",
                rs->{amounts.put(rs.getString(1),rs.getLong(2));},args);
            breakdown.put(column.equals("category")?"type":column,amounts);
        }
        out.put("breakdown",breakdown);
        return out;
    }
}
