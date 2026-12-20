package local.inf513.command;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import local.inf513.email.inbound.EnvelopeAuthenticator;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.Year;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * CU3/CU4 command handler. Dispatcher contract:
 * {@code academic.execute(parsed.command(), parsed.parameters(), connection, actor)}.
 * Invoke inside the command savepoint; actor must be the authenticated active user.
 */
public final class AcademicCommands {
    private static final Map<String, Taxonomy> TAXONOMIES = Map.of(
            "TIPO_PRODUCTO", new Taxonomy("product_types", true),
            "LINEA_INVESTIGACION", new Taxonomy("research_lines", false),
            "AREA_TEMATICA", new Taxonomy("subject_areas", false));
    private static final ObjectMapper JSON = new ObjectMapper();

    public String execute(String command, List<String> args, Connection db, EnvelopeAuthenticator.Actor actor)
            throws SQLException, CommandParser.CommandException {
        CommandSqlSupport.requireRole(actor, CommandSqlSupport.ACADEMIC);
        return switch (command) {
            case "PRODUCTO_CREAR" -> createProduct(object(arg(args, 0), PRODUCT_FIELDS, true), db, actor);
            case "PRODUCTO_ACTUALIZAR" -> updateProduct(id(arg(args, 0)), object(arg(args, 1), PRODUCT_FIELDS, false), db, actor);
            case "CLASIFICACIONES" -> classifications(db);
            case "TIPO_PRODUCTO_CREAR", "TIPO_PRODUCTO_ACTUALIZAR",
                 "LINEA_INVESTIGACION_CREAR", "LINEA_INVESTIGACION_ACTUALIZAR",
                 "AREA_TEMATICA_CREAR", "AREA_TEMATICA_ACTUALIZAR" -> taxonomy(command, args, db, actor);
            case "MIS_PROYECTOS" -> listOwned(db, actor, "research_projects", "Proyectos propios");
            case "MIS_EXTENSIONES" -> listOwned(db, actor, "extension_records", "Registros propios de extensión");
            case "PROYECTO_CREAR" -> createProject(object(arg(args, 0), PROJECT_FIELDS, true), db, actor);
            case "PROYECTO_ACTUALIZAR" -> updateProject(id(arg(args, 0)), object(arg(args, 1), PROJECT_FIELDS, false), db, actor);
            case "EXTENSION_CREAR" -> createExtension(object(arg(args, 0), EXTENSION_FIELDS, true), db, actor);
            case "EXTENSION_ACTUALIZAR" -> updateExtension(id(arg(args, 0)), object(arg(args, 1), EXTENSION_FIELDS, false), db, actor);
            case "TIPOS_EXTENSION" -> typeList(db);
            case "TIPO_EXTENSION_CREAR" -> extensionType(null, object(arg(args, 0), TYPE_FIELDS, true), db, actor);
            case "TIPO_EXTENSION_ACTUALIZAR" -> extensionType(id(arg(args, 0)), object(arg(args, 1), TYPE_FIELDS, false), db, actor);
            default -> throw error("unknown_command");
        };
    }

    private static final Set<String> PRODUCT_FIELDS = Set.of("title", "product_type_id", "research_line_id",
            "subject_area_id", "authors", "academic_unit_id", "production_year", "summary", "keywords");
    private static final Set<String> PROJECT_FIELDS = Set.of("research_line_id", "title", "researchers",
            "start_date", "end_date", "summary", "product_codes");
    private static final Set<String> EXTENSION_FIELDS = Set.of("extension_type_id", "title", "organization_name",
            "start_date", "end_date", "summary", "participants");
    private static final Set<String> TYPE_FIELDS = Set.of("name", "is_active");

    private String createProduct(JsonNode p, Connection c, EnvelopeAuthenticator.Actor a) throws SQLException, CommandParser.CommandException {
        require(p, Set.of("title", "product_type_id", "research_line_id", "subject_area_id", "authors",
                "academic_unit_id", "production_year", "summary", "keywords"));
        validateProduct(p);
        for (String key : List.of("product_type_id", "research_line_id", "subject_area_id")) {
            if (!activeTaxonomy(c, switch (key) {
                case "product_type_id" -> "product_types";
                case "research_line_id" -> "research_lines";
                default -> "subject_areas";
            }, p.path(key).asLong())) throw error("parameters");
        }
        String code = "AP-" + UUID.randomUUID().toString().replace("-", "").substring(0, 26).toUpperCase();
        long id;
        try (PreparedStatement s = c.prepareStatement("""
                INSERT INTO academic_products(code,owner_id,product_type_id,research_line_id,subject_area_id,title,
                academic_unit_id,production_year,summary,status,created_at,updated_at)
                VALUES(?,?,?,?,?,?,?,?,?,'draft',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
                """, java.sql.Statement.RETURN_GENERATED_KEYS)) {
            s.setString(1, code); s.setLong(2, a.id()); s.setLong(3, p.path("product_type_id").asLong());
            s.setLong(4, p.path("research_line_id").asLong()); s.setLong(5, p.path("subject_area_id").asLong());
            s.setString(6, p.path("title").asText()); s.setLong(7, p.path("academic_unit_id").asLong());
            s.setInt(8, p.path("production_year").asInt()); s.setString(9, p.path("summary").asText());
            s.executeUpdate();
            try (ResultSet r = s.getGeneratedKeys()) { r.next(); id = r.getLong(1); }
        }
        replaceAuthors(c, id, p.path("authors"));
        replaceKeywords(c, id, p.path("keywords"));
        return "Producto borrador creado: " + code + ".";
    }

    private String updateProduct(long id, JsonNode p, Connection c, EnvelopeAuthenticator.Actor a) throws SQLException, CommandParser.CommandException {
        if (p.isEmpty()) throw error("parameters");
        validateProduct(p);
        String code;
        try (PreparedStatement s = c.prepareStatement("SELECT code,status FROM academic_products WHERE id=? AND (owner_id=? OR ?='administrator') FOR UPDATE")) {
            s.setLong(1,id); s.setLong(2,a.id()); s.setString(3,a.role());
            try (ResultSet r=s.executeQuery()) {
                if (!r.next()) throw error("not_found");
                if (!Set.of("draft","observed").contains(r.getString("status"))) throw error("forbidden");
                code=r.getString("code");
            }
        }
        updateAllowed(c, "academic_products", id, p, Map.of("title","title","product_type_id","product_type_id",
                "research_line_id","research_line_id","subject_area_id","subject_area_id","academic_unit_id","academic_unit_id",
                "production_year","production_year","summary","summary"));
        if (p.has("authors")) replaceAuthors(c,id,p.path("authors"));
        if (p.has("keywords")) replaceKeywords(c,id,p.path("keywords"));
        return "Producto borrador actualizado: " + code + ".";
    }

    private String classifications(Connection c) throws SQLException {
        List<String> out = new ArrayList<>(); out.add("Clasificaciones activas (máximo 20 por grupo):");
        for (String table : List.of("product_types","research_lines","subject_areas")) {
            try (PreparedStatement s=c.prepareStatement("SELECT id,name FROM "+table+" WHERE is_active=true ORDER BY name LIMIT 20");
                 ResultSet r=s.executeQuery()) {
                while(r.next()) out.add(table+" | "+r.getLong(1)+" | "+CommandSqlSupport.safe(r.getString(2),100));
            }
        }
        return String.join("\n",out);
    }

    private String taxonomy(String command, List<String> args, Connection c, EnvelopeAuthenticator.Actor a) throws SQLException, CommandParser.CommandException {
        CommandSqlSupport.requireAdministrator(a);
        String key=command.substring(0,command.lastIndexOf('_'));
        Taxonomy t=TAXONOMIES.get(key);
        boolean update=command.endsWith("ACTUALIZAR");
        long itemId=update?id(arg(args,0)):0;
        JsonNode p=object(arg(args,update?1:0),t.productType?Set.of("name","group","is_active"):Set.of("name","is_active"),!update);
        if ((!update && !p.has("name")) || p.has("name") && (!p.path("name").isTextual() || p.path("name").asText().isBlank() || p.path("name").asText().length()>160)) throw error("parameters");
        String group=p.path("group").asText();
        if(t.productType && p.has("group") && (!Set.of("research","extension","academic").contains(group))) throw error("parameters");
        if(t.productType && !update && !p.has("group")) throw error("parameters");
        return saveNamed(c,t.table,itemId,p,t.productType);
    }

    private String saveNamed(Connection c,String table,long id,JsonNode p,boolean grouped) throws SQLException {
        boolean create=id==0;
        String sql=create ? "INSERT INTO "+table+"(name"+(grouped?",\"group\"":"")+",is_active,created_at,updated_at) VALUES(?"+(grouped?",?":"")+",?,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)"
                : "UPDATE "+table+" SET name=COALESCE(?,name)"+(grouped?",\"group\"=COALESCE(?,\"group\")":"")+",is_active=COALESCE(?,is_active),updated_at=CURRENT_TIMESTAMP WHERE id=?";
        try(PreparedStatement s=c.prepareStatement(sql)){
            int i=1; if(create||p.has("name"))s.setString(i++,p.path("name").asText()); else s.setNull(i++,java.sql.Types.VARCHAR);
            if(grouped){if(create||p.has("group"))s.setString(i++,p.path("group").asText());else s.setNull(i++,java.sql.Types.VARCHAR);}
            if(create||p.has("is_active"))s.setBoolean(i++,p.has("is_active")?p.path("is_active").asBoolean():true);else s.setNull(i++,java.sql.Types.BOOLEAN);
            if(!create)s.setLong(i,id); s.executeUpdate();
        }
        return "Clasificación guardada.";
    }

    private String listOwned(Connection c, EnvelopeAuthenticator.Actor a, String table, String label) throws SQLException {
        List<String> lines=new ArrayList<>(); lines.add(label+" (máximo 10):");
        try(PreparedStatement s=c.prepareStatement("SELECT id,title,status FROM "+table+" WHERE owner_id=? ORDER BY updated_at DESC,id DESC LIMIT 10")){
            s.setLong(1,a.id()); try(ResultSet r=s.executeQuery()){while(r.next())lines.add(r.getLong("id")+" | "+CommandSqlSupport.safe(r.getString("title"),120)+" | "+r.getString("status"));}
        }
        return String.join("\n",lines);
    }

    private String createProject(JsonNode p,Connection c,EnvelopeAuthenticator.Actor a) throws SQLException,CommandParser.CommandException {
        require(p,Set.of("research_line_id","title","researchers","start_date","summary"));
        validateDates(p); long line=p.path("research_line_id").asLong(); if(!activeTaxonomy(c,"research_lines",line))throw error("parameters");
        long id=insertRecord(c,"research_projects",line,a.id(),p);
        replaceResearchers(c,id,p.path("researchers"));
        linkProducts(c,id,p.path("product_codes"),a);
        return "Proyecto borrador "+id+" creado.";
    }

    private String updateProject(long id,JsonNode p,Connection c,EnvelopeAuthenticator.Actor a)throws SQLException,CommandParser.CommandException{
        if(p.isEmpty())throw error("parameters"); authorize(c,"research_projects",id,a);
        validateMergedDates(c,"research_projects",id,p);
        updateAllowed(c,"research_projects",id,p,Map.of("research_line_id","research_line_id","title","title","start_date","start_date","end_date","end_date","summary","summary"));
        if(p.has("researchers"))replaceResearchers(c,id,p.path("researchers"));
        if(p.has("product_codes"))linkProducts(c,id,p.path("product_codes"),a);
        return "Proyecto "+id+" actualizado.";
    }

    private String createExtension(JsonNode p,Connection c,EnvelopeAuthenticator.Actor a)throws SQLException,CommandParser.CommandException{
        require(p,Set.of("extension_type_id","title","organization_name","start_date","summary")); validateDates(p);
        long id=insertRecord(c,"extension_records",p.path("extension_type_id").asLong(),a.id(),p);
        if(p.has("participants"))replaceParticipants(c,id,p.path("participants"));
        return "Registro de extensión "+id+" creado como borrador.";
    }

    private String updateExtension(long id,JsonNode p,Connection c,EnvelopeAuthenticator.Actor a)throws SQLException,CommandParser.CommandException{
        if(p.isEmpty())throw error("parameters");authorize(c,"extension_records",id,a);
        validateMergedDates(c,"extension_records",id,p);
        updateAllowed(c,"extension_records",id,p,Map.of("extension_type_id","extension_type_id","title","title","start_date","start_date","end_date","end_date","summary","summary"));
        if (p.has("organization_name")) {
            Long organizationId = p.path("organization_name").isNull() ? null : organizationId(c, p.path("organization_name").asText());
            try (PreparedStatement s = c.prepareStatement(
                    "UPDATE extension_records SET organization_id=?,updated_at=CURRENT_TIMESTAMP WHERE id=?")) {
                s.setObject(1, organizationId); s.setLong(2, id); s.executeUpdate();
            }
        }
        if(p.has("participants"))replaceParticipants(c,id,p.path("participants"));
        return "Registro de extensión "+id+" actualizado.";
    }

    private String typeList(Connection c)throws SQLException{
        List<String> lines=new ArrayList<>();lines.add("Tipos de extensión activos (máximo 20):");
        try(PreparedStatement s=c.prepareStatement("SELECT id,name FROM extension_types WHERE is_active=true ORDER BY name LIMIT 20");ResultSet r=s.executeQuery()){while(r.next())lines.add(r.getLong(1)+" | "+CommandSqlSupport.safe(r.getString(2),100));}
        return String.join("\n",lines);
    }

    private String extensionType(Long id,JsonNode p,Connection c,EnvelopeAuthenticator.Actor a)throws SQLException,CommandParser.CommandException{
        CommandSqlSupport.requireAdministrator(a);
        if(!p.has("name")||!p.path("name").isTextual()||p.path("name").asText().isBlank()||p.path("name").asText().length()>160)throw error("parameters");
        String sql=id==null?"INSERT INTO extension_types(name,is_active,created_at,updated_at) VALUES(?,?,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)":"UPDATE extension_types SET name=?,is_active=COALESCE(?,is_active),updated_at=CURRENT_TIMESTAMP WHERE id=?";
        try(PreparedStatement s=c.prepareStatement(sql)){s.setString(1,p.path("name").asText());if(id==null)s.setBoolean(2,p.has("is_active")?p.path("is_active").asBoolean():true);else{s.setObject(2,p.has("is_active")?p.path("is_active").asBoolean():null);s.setLong(3,id);}s.executeUpdate();}
        return "Tipo de extensión guardado.";
    }

    private static JsonNode object(String value,Set<String> allowed,boolean create)throws CommandParser.CommandException{
        try{JsonNode n=JSON.readTree(value);if(n==null||!n.isObject()||n.isEmpty()&&!create)throw error("parameters");n.fieldNames().forEachRemaining(k->{if(!allowed.contains(k))throw new IllegalArgumentException("field");});return n;}
        catch(JsonProcessingException|IllegalArgumentException e){throw error("parameters");}
    }
    private static void validateProduct(JsonNode p)throws CommandParser.CommandException{
        for(String k:List.of("title","summary"))if(p.has(k)&&(!p.path(k).isTextual()||p.path(k).asText().isBlank()))throw error("parameters");
        limits(p,"title",180);limits(p,"summary",2000);
        if(p.has("production_year")&&(!p.path("production_year").canConvertToInt()||p.path("production_year").asInt()<1900||p.path("production_year").asInt()>Year.now().getValue()))throw error("parameters");
        for(String k:List.of("product_type_id","research_line_id","subject_area_id","academic_unit_id"))if(p.has(k)&&!positiveInt(p.path(k)))throw error("parameters");
        if(p.has("authors"))stringArray(p.path("authors"),1,10,100);
        if(p.has("keywords"))stringArray(p.path("keywords"),0,10,60);
    }
    private static void require(JsonNode p,Set<String> keys)throws CommandParser.CommandException{for(String k:keys)if(!p.has(k))throw error("parameters");}
    private static void limits(JsonNode p,String k,int n)throws CommandParser.CommandException{if(p.has(k)&&p.path(k).asText().length()>n)throw error("parameters");}
    private static boolean positiveInt(JsonNode n){return n.isIntegralNumber()&&n.canConvertToLong()&&n.asLong()>0;}
    private static void stringArray(JsonNode n,int min,int max,int len)throws CommandParser.CommandException{if(!n.isArray()||n.size()<min||n.size()>max)throw error("parameters");for(JsonNode v:n)if(!v.isTextual()||v.asText().isBlank()||v.asText().length()>len)throw error("parameters");}
    private static void validateDates(JsonNode p)throws CommandParser.CommandException{try{LocalDate start=p.has("start_date")?LocalDate.parse(p.path("start_date").asText()):null;LocalDate end=p.has("end_date")&&!p.path("end_date").isNull()?LocalDate.parse(p.path("end_date").asText()):null;if(start!=null&&end!=null&&end.isBefore(start))throw error("parameters");}catch(java.time.DateTimeException e){throw error("parameters");}}
    private static void validateMergedDates(Connection c,String table,long id,JsonNode changes)
            throws SQLException,CommandParser.CommandException {
        LocalDate start;
        LocalDate end;
        try(PreparedStatement s=c.prepareStatement("SELECT start_date,end_date FROM "+table+" WHERE id=? FOR UPDATE")) {
            s.setLong(1,id);
            try(ResultSet r=s.executeQuery()) {
                if(!r.next())throw error("not_found");
                java.sql.Date storedStart=r.getDate("start_date"), storedEnd=r.getDate("end_date");
                start=storedStart==null?null:storedStart.toLocalDate();
                end=storedEnd==null?null:storedEnd.toLocalDate();
            }
        }
        try {
            if(changes.has("start_date")) {
                JsonNode value=changes.path("start_date");
                if(!value.isTextual())throw error("parameters");
                start=LocalDate.parse(value.asText());
            }
            if(changes.has("end_date")) {
                JsonNode value=changes.path("end_date");
                if(value.isNull())end=null;
                else if(value.isTextual())end=LocalDate.parse(value.asText());
                else throw error("parameters");
            }
            if(start!=null&&end!=null&&end.isBefore(start))throw error("parameters");
        } catch(java.time.DateTimeException e) { throw error("parameters"); }
    }
    private static long id(String s)throws CommandParser.CommandException{if(s==null||!s.matches("[1-9][0-9]{0,8}"))throw error("parameters");return Long.parseLong(s);}
    private static String arg(List<String>a,int i)throws CommandParser.CommandException{if(i>=a.size())throw error("parameters");return a.get(i);}
    private static CommandParser.CommandException error(String code){return new CommandParser.CommandException(code);}
    private static boolean activeTaxonomy(Connection c,String table,long id)throws SQLException{try(PreparedStatement s=c.prepareStatement("SELECT 1 FROM "+table+" WHERE id=? AND is_active=true")){s.setLong(1,id);try(ResultSet r=s.executeQuery()){return r.next();}}}
    private static void replaceAuthors(Connection c,long id,JsonNode names)throws SQLException{try(PreparedStatement d=c.prepareStatement("DELETE FROM academic_product_authors WHERE academic_product_id=?")){d.setLong(1,id);d.executeUpdate();}int pos=0;for(JsonNode n:names){long person=personId(c,n.asText().trim());try(PreparedStatement s=c.prepareStatement("INSERT INTO academic_product_authors(academic_product_id,person_id,position) VALUES(?,?,?)")){s.setLong(1,id);s.setLong(2,person);s.setInt(3,++pos);s.executeUpdate();}}}
    private static void replaceKeywords(Connection c,long id,JsonNode names)throws SQLException{try(PreparedStatement d=c.prepareStatement("DELETE FROM academic_product_keywords WHERE academic_product_id=?")){d.setLong(1,id);d.executeUpdate();}Set<String>seen=new HashSet<>();for(JsonNode n:names){String name=n.asText().trim();if(!seen.add(name.toLowerCase(java.util.Locale.ROOT)))continue;long keyword;try(PreparedStatement s=c.prepareStatement("INSERT INTO keywords(name) VALUES(?) ON CONFLICT (lower(btrim(name))) DO UPDATE SET name=EXCLUDED.name RETURNING id")){s.setString(1,name);try(ResultSet r=s.executeQuery()){r.next();keyword=r.getLong(1);}}try(PreparedStatement s=c.prepareStatement("INSERT INTO academic_product_keywords(academic_product_id,keyword_id) VALUES(?,?)")){s.setLong(1,id);s.setLong(2,keyword);s.executeUpdate();}}}
    private static long personId(Connection c,String name)throws SQLException{try(PreparedStatement s=c.prepareStatement("INSERT INTO persons(name) VALUES(?)",java.sql.Statement.RETURN_GENERATED_KEYS)){s.setString(1,name);s.executeUpdate();try(ResultSet r=s.getGeneratedKeys()){r.next();return r.getLong(1);}}}
    private static long organizationId(Connection c,String name)throws SQLException{try(PreparedStatement s=c.prepareStatement("INSERT INTO organizations(name) VALUES(?) ON CONFLICT(name) DO UPDATE SET name=EXCLUDED.name RETURNING id")){s.setString(1,name);try(ResultSet r=s.executeQuery()){r.next();return r.getLong(1);}}}
    private static long insertRecord(Connection c,String table,long value,long owner,JsonNode p)throws SQLException,CommandParser.CommandException{
        boolean project=table.equals("research_projects");
        if(!activeTaxonomy(c,project?"research_lines":"extension_types",value))throw error("parameters");
        String fields=project?"research_line_id,title,start_date,end_date,summary":"extension_type_id,title,organization_id,start_date,end_date,summary";
        String insert="INSERT INTO "+table+"(owner_id,"+fields+",status,created_at,updated_at) VALUES("+(project?"?,?,?,?,?,?":"?,?,?,?,?,?,?")+",'draft',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP) RETURNING id";
        try(PreparedStatement s=c.prepareStatement(insert)){
            s.setLong(1,owner);s.setLong(2,value);s.setString(3,p.path("title").asText());
            int i=4;
            if(!project)s.setObject(i++,p.hasNonNull("organization_name")?organizationId(c,p.path("organization_name").asText()):null);
            s.setObject(i++,p.hasNonNull("start_date")?p.path("start_date").asText():null);
            s.setObject(i++,p.hasNonNull("end_date")?p.path("end_date").asText():null);
            s.setString(i,p.path("summary").asText());
            try(ResultSet r=s.executeQuery()){r.next();return r.getLong(1);}
        }
    }
    private static void authorize(Connection c,String table,long id,EnvelopeAuthenticator.Actor a)throws SQLException,CommandParser.CommandException{try(PreparedStatement s=c.prepareStatement("SELECT owner_id FROM "+table+" WHERE id=?")){s.setLong(1,id);try(ResultSet r=s.executeQuery()){if(!r.next())throw error("not_found");if(r.getLong(1)!=a.id()&&!"administrator".equals(a.role()))throw error("forbidden");}}}
    private static void updateAllowed(Connection c,String table,long id,JsonNode p,Map<String,String> allowed)throws SQLException{List<String> sets=new ArrayList<>();List<Object> values=new ArrayList<>();p.fieldNames().forEachRemaining(k->{if(allowed.containsKey(k)){sets.add(k+"=?");JsonNode v=p.path(k);values.add(k.equals("keywords")?v.toString():v.isNull()?null:v.isIntegralNumber()?v.asLong():v.asText());}});if(sets.isEmpty())return;sets.add("updated_at=CURRENT_TIMESTAMP");try(PreparedStatement s=c.prepareStatement("UPDATE "+table+" SET "+String.join(",",sets)+" WHERE id=?")){int i=1;for(Object v:values)s.setObject(i++,v);s.setLong(i,id);s.executeUpdate();}}
    private static void replaceResearchers(Connection c,long id,JsonNode v)throws SQLException,CommandParser.CommandException{if(!v.isArray()||v.size()<1||v.size()>10)throw error("parameters");try(PreparedStatement s=c.prepareStatement("DELETE FROM research_project_researchers WHERE research_project_id=?")){s.setLong(1,id);s.executeUpdate();}int p=0;for(JsonNode n:v){if(!n.isObject()||n.hasNonNull("extra")||!n.path("name").isTextual())throw error("parameters");long person=personId(c,n.path("name").asText().trim());try(PreparedStatement s=c.prepareStatement("INSERT INTO research_project_researchers(research_project_id,person_id,position) VALUES(?,?,?)")){s.setLong(1,id);s.setLong(2,person);s.setInt(3,++p);s.executeUpdate();}}}
    private static void replaceParticipants(Connection c,long id,JsonNode v)throws SQLException,CommandParser.CommandException{stringArray(v,0,15,100);try(PreparedStatement s=c.prepareStatement("DELETE FROM extension_record_participants WHERE extension_record_id=?")){s.setLong(1,id);s.executeUpdate();}int p=0;for(JsonNode n:v){long person=personId(c,n.asText().trim());try(PreparedStatement s=c.prepareStatement("INSERT INTO extension_record_participants(extension_record_id,person_id,position) VALUES(?,?,?)")){s.setLong(1,id);s.setLong(2,person);s.setInt(3,++p);s.executeUpdate();}}}
    private static void linkProducts(Connection c,long id,JsonNode codes,EnvelopeAuthenticator.Actor a)throws SQLException,CommandParser.CommandException{if(!codes.isArray()||codes.size()>10)throw error("parameters");try(PreparedStatement d=c.prepareStatement("DELETE FROM research_project_products WHERE research_project_id=?")){d.setLong(1,id);d.executeUpdate();}Set<String>seen=new HashSet<>();for(JsonNode code:codes){if(!code.isTextual()||!code.asText().matches("AP-[A-Z0-9]{26}")||!seen.add(code.asText()))throw error("parameters");try(PreparedStatement q=c.prepareStatement("SELECT id,owner_id FROM academic_products WHERE code=?")){q.setString(1,code.asText());try(ResultSet r=q.executeQuery()){if(!r.next()||r.getLong("owner_id")!=a.id()&&!"administrator".equals(a.role()))throw error("parameters");try(PreparedStatement s=c.prepareStatement("INSERT INTO research_project_products(research_project_id,academic_product_id) VALUES(?,?)")){s.setLong(1,id);s.setLong(2,r.getLong("id"));s.executeUpdate();}}}}}
    private record Taxonomy(String table,boolean productType){}
}
