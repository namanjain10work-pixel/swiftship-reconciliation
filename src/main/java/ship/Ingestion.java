package ship;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.*;
import java.time.format.*;
import java.util.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
class Ingestion {
    static final Instant CLOSE = Instant.parse("2026-11-30T23:59:59Z");
    static final DateTimeFormatter LOCAL = DateTimeFormatter.ofPattern("dd/MM/uuuu HH:mm")
        .withResolverStyle(ResolverStyle.STRICT);
    final JdbcTemplate db;
    final ObjectMapper mapper;
    final Map<String,JsonNode> seed = new LinkedHashMap<>();

    Ingestion(JdbcTemplate db, ObjectMapper mapper) throws IOException {
        this.db = db;
        this.mapper = mapper;
        for (String s : List.of("erp","tracking","billing")) {
            try (var file = new ClassPathResource("data/"+s+".json").getInputStream()) {
                seed.put(s,mapper.readTree(file));
            }
        }
    }

    JsonNode read(String json) {
        try { return mapper.readTree(json); }
        catch (IOException e) { throw new IllegalStateException(e); }
    }

    String field(JsonNode row,String key,String... options) {
        if (!row.hasNonNull(key)) throw new IllegalArgumentException("Missing "+key);
        String s = row.path(key).asText();
        if (!row.get(key).isTextual() || !s.matches("[A-Za-z0-9_-]{1,48}"))
            throw new IllegalArgumentException(key+" requires a nonempty code (maximum 48 characters)");
        if (options.length>0 && !Arrays.asList(options).contains(s))
            throw new IllegalArgumentException(key+" must be one of "+Arrays.toString(options));
        return s;
    }

    String time(JsonNode row,String key) {
        String s=row.path(key).asText();
        try {
            Instant t=s.contains("/") ? LocalDateTime.parse(s,LOCAL).toInstant(ZoneOffset.UTC)
                                      : OffsetDateTime.parse(s).toInstant();
            if(key.equals("at") && t.isAfter(CLOSE)) throw new IllegalArgumentException("at exceeds snapshot close");
            return t.toString();
        } catch(DateTimeException ex) {
            throw new IllegalArgumentException(key+": invalid timestamp '"+s+"'. Use ISO with offset or DD/MM/YYYY HH:MM UTC");
        }
    }

    long money(JsonNode row,String key) {
        String s=row.path(key).asText().trim();
        boolean eur=s.startsWith("EUR ");
        s=s.replaceFirst("^(EUR |USD |[$])","").replaceFirst(" USD$","");
        if (s.matches("[0-9]+,[0-9]{2}")) s=s.replace(',','.');
        if(!s.matches("([0-9]+|[0-9]{1,3}(,[0-9]{3})+)([.][0-9]{1,2})?") || s.length()>15)
            throw new IllegalArgumentException(key+": invalid money '"+row.path(key).asText()+"'");
        return db.queryForObject("""
            SELECT CAST(ROUND(CAST(? AS DECIMAL(18,2)) *
              CASE WHEN ? = 1 THEN 110 ELSE 100 END,0) AS BIGINT)
            """,Long.class,new BigDecimal(s.replace(",","")),eur?1:0);
    }

    ObjectNode normalize(String source,JsonNode row) {
        ObjectNode n=mapper.createObjectNode();
        n.put("id",field(row,"id"));
        if(source.equals("erp")) {
            n.put("due",time(row,"due")).put("carrier",field(row,"carrier"))
             .put("tier",field(row,"tier","Enterprise","Standard"))
             .put("state",field(row,"state","Active","Cancelled"))
             .put("rate",money(row,"rate")).put("value",money(row,"value"));
        } else {
            n.put("order",field(row,"order")).put("at",time(row,"at"));
            if(source.equals("billing"))
                n.put("carrier",field(row,"carrier")).put("amount",money(row,"amount"));
            else n.put("status",field(row,"status","PickedUp","InTransit","Delayed","OutForDelivery","Delivered"));
        }
        return n;
    }

    // Validate before writing. Only validation errors can enter quarantine.
    void load(String w,String source,Iterable<JsonNode> rows,boolean replay) {
        Map<String,String> existing = new HashMap<>();
        db.query("select rid,normalized from feeds where wid=? and source=?",
            rs->{existing.put(rs.getString(1),rs.getString(2));},w,source);
        List<Object[]> batch=new ArrayList<>();
        for(JsonNode row:rows) {
            try {
                ObjectNode n=normalize(source,row);
                String id=n.path("id").asText();
                String old=existing.putIfAbsent(id,n.toString());
                if(old==null) batch.add(new Object[]{w,source,id,row.toString(),n.toString()});
                else if(!old.equals(n.toString())) throw new IllegalArgumentException("Conflicting content for "+id);
            } catch(IllegalArgumentException e) {
                if(replay) throw e;
                if(db.queryForObject("select count(*) from quarantine where wid=? and source=? and raw=?",
                        Long.class,w,source,row.toString())==0)
                    db.update("insert into quarantine(wid,source,raw,reason) values(?,?,?,?)",w,source,row.toString(),e.getMessage());
            }
        }
        if(!batch.isEmpty()) db.batchUpdate("insert into feeds(wid,source,rid,raw,normalized) values(?,?,?,?,?)",batch);
    }
}
