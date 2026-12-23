package vn.edu.se10.bluemoon.feedback;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import javax.imageio.ImageIO;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.edu.se10.bluemoon.common.audit.AuditService;
import vn.edu.se10.bluemoon.identity.application.AuthenticatedUser;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT, properties="app.reminder.enabled=false")
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class FeedbackIT {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired DataSource dataSource;
    @Autowired PasswordEncoder encoder;
    @org.springframework.boot.test.web.server.LocalServerPort int port;
    @MockitoBean Clock clock;
    @MockitoSpyBean AuditService audit;
    @MockitoSpyBean vn.edu.se10.bluemoon.feedback.persistence.FeedbackStore feedbackStore;
    final JsonMapper json=JsonMapper.builder().build();
    final Instant base=Instant.parse("2026-12-12T00:00:00Z");
    String marker; long houseA,houseB,a1,a2,b1,admin,accountant,orphan;
    RequestPostProcessor ra1,ra2,rb1,adm,acc,none;
    @BeforeEach void setup() {
        when(clock.instant()).thenReturn(base);
        when(clock.getZone()).thenReturn(ZoneOffset.UTC);
        marker="fb"+UUID.randomUUID().toString().replace("-","").substring(0,16);
        houseA=home("a"); houseB=home("b");
        a1=user("a1","RESIDENT",houseA); a2=user("a2","RESIDENT",houseA); b1=user("b1","RESIDENT",houseB);
        admin=user("adm","ADMIN",null); accountant=user("acc","ACCOUNTANT",null); orphan=user("orphan","RESIDENT",null);
        ra1=auth(a1,"RESIDENT",houseA); ra2=auth(a2,"RESIDENT",houseA); rb1=auth(b1,"RESIDENT",houseB);
        adm=auth(admin,"ADMIN",null); acc=auth(accountant,"ACCOUNTANT",null); none=auth(orphan,"RESIDENT",null);
    }
    @AfterEach void cleanup() {
        reset(audit,feedbackStore);
        jdbc.update("DELETE FROM SPRING_SESSION WHERE PRINCIPAL_NAME LIKE ?",marker+"%");
        jdbc.update("DELETE i FROM feedback_images i JOIN feedback f ON i.feedback_id=f.id WHERE f.created_by IN (SELECT id FROM users WHERE username LIKE ?)",marker+"%");
        jdbc.update("DELETE FROM feedback WHERE created_by IN (SELECT id FROM users WHERE username LIKE ?)",marker+"%");
        jdbc.update("DELETE FROM audit_log WHERE actor_user_id IN (SELECT id FROM users WHERE username LIKE ?)",marker+"%");
        jdbc.update("DELETE FROM users WHERE username LIKE ?",marker+"%");
        jdbc.update("DELETE FROM households WHERE household_code LIKE ?",marker+"%");
    }
    long home(String suffix) { String code=marker+suffix; jdbc.update("INSERT INTO households(household_code,apartment_code,area_m2,status,created_at,updated_at) VALUES(?,?,50,'ACTIVE',NOW(6),NOW(6))",code,code); return jdbc.queryForObject("SELECT id FROM households WHERE household_code=?",Long.class,code); }
    long user(String suffix,String role,Long house) { String name=marker+suffix; jdbc.update("INSERT INTO users(role_id,username,password_hash,full_name,status,household_id,created_at,updated_at) VALUES((SELECT id FROM roles WHERE code=?),?,?, 'test','ACTIVE',?,NOW(6),NOW(6))",role,name,encoder.encode("test-only-pass"),house); return jdbc.queryForObject("SELECT id FROM users WHERE username=?",Long.class,name); }
    RequestPostProcessor auth(long id,String role,Long house) { var principal=new AuthenticatedUser(id,"test","test",role,house,false); return authentication(UsernamePasswordAuthenticationToken.authenticated(principal,null,List.of(new SimpleGrantedAuthority("ROLE_"+role)))); }
    byte[] image(String format,int width,int height) throws Exception { var img=new BufferedImage(width,height,BufferedImage.TYPE_INT_RGB); var out=new ByteArrayOutputStream(); assertTrue(ImageIO.write(img,format,out)); return out.toByteArray(); }
    MockMultipartFile file(String name,byte[] bytes) { return new MockMultipartFile(name,"x.jpg","image/jpeg",bytes); }
    MvcResult send(RequestPostProcessor who,String text,MockMultipartFile... files) throws Exception { var req=multipart("/api/v1/resident/feedback"); for(var f:files) req.file(f); if(text!=null) req.param("description",text); return mvc.perform(req.with(who).with(csrf().asHeader())).andReturn(); }
    MvcResult getAs(RequestPostProcessor who,String path) throws Exception { return mvc.perform(get(path).with(who)).andReturn(); }
    MvcResult purge() throws Exception { return mvc.perform(post("/api/v1/feedback/purge").with(adm).with(csrf())).andReturn(); }
    JsonNode body(MvcResult result) throws Exception { return json.readTree(result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8)); }
    void status(MvcResult r,int status) throws Exception { assertEquals(status,r.getResponse().getStatus(),r.getResponse().getContentAsString()); }
    void code(MvcResult r,int status,String code) throws Exception { status(r,status); assertEquals(code,body(r).get("code").asString()); }
    long id(MvcResult r) throws Exception { status(r,201); return body(r).get("id").asLong(); }
    long imageId(MvcResult r) throws Exception { return body(r).get("images").get(0).get("id").asLong(); }
    long insertFeedback(long owner,long house,String state,Instant created,Instant completed) { jdbc.update("INSERT INTO feedback(household_id,created_by,description,status,created_at,completed_at) VALUES(?,?,'desc',?,?,?)",house,owner,state,Timestamp.from(created),completed==null?null:Timestamp.from(completed)); return jdbc.queryForObject("SELECT LAST_INSERT_ID()",Long.class); }
    long insertImage(long feedback) { jdbc.update("INSERT INTO feedback_images(feedback_id,position,content_type,content) VALUES(?,1,'image/png',?)",feedback,new byte[]{1}); return jdbc.queryForObject("SELECT LAST_INSERT_ID()",Long.class); }
    int count(String table) { return jdbc.queryForObject("SELECT COUNT(*) FROM "+table+" WHERE "+(table.equals("feedback")?"created_by":"actor_user_id")+" IN (SELECT id FROM users WHERE username LIKE ?)",Integer.class,marker+"%"); }
    int countImages() { return jdbc.queryForObject("SELECT COUNT(*) FROM feedback_images i JOIN feedback f ON f.id=i.feedback_id WHERE f.created_by IN (SELECT id FROM users WHERE username LIKE ?)",Integer.class,marker+"%"); }
    String path(long feedback,long image) { return "/api/v1/resident/feedback/"+feedback+"/images/"+image; }
    String adminPath(long feedback,long image) { return "/api/v1/feedback/"+feedback+"/images/"+image; }
    void constraint(int errorCode,String constraint,org.junit.jupiter.api.function.Executable action) {
        var failure=assertThrows(org.springframework.dao.DataAccessException.class,action);
        Throwable cause=failure;
        while (cause!=null && !(cause instanceof java.sql.SQLException)) cause=cause.getCause();
        assertInstanceOf(java.sql.SQLException.class,cause);
        var sql=(java.sql.SQLException)cause;
        assertEquals(errorCode,sql.getErrorCode()); assertTrue(sql.getMessage().contains(constraint),sql.getMessage());
    }
    @Test void qa01_schemaConstraints() {
        constraint(3819,"ck_feedback_status",()->insertFeedback(a1,houseA,"X",base,null));
        constraint(3819,"ck_feedback_completed",()->insertFeedback(a1,houseA,"NEW",base,base));
        constraint(3819,"ck_feedback_completed",()->insertFeedback(a1,houseA,"COMPLETED",base,null));
        constraint(1452,"fk_feedback_household",()->insertFeedback(a1,Long.MAX_VALUE,"NEW",base,null));
        constraint(1452,"fk_feedback_creator",()->insertFeedback(Long.MAX_VALUE,houseA,"NEW",base,null));
        long f=insertFeedback(a1,houseA,"NEW",base,null);
        for(int position:new int[]{0,4}) constraint(3819,"ck_feedback_image_position",()->jdbc.update("INSERT INTO feedback_images(feedback_id,position,content_type,content) VALUES(?,?,'image/png',?)",f,position,new byte[]{1}));
        constraint(3819,"ck_feedback_image_type",()->jdbc.update("INSERT INTO feedback_images(feedback_id,position,content_type,content) VALUES(?,1,'image/gif',?)",f,new byte[]{1}));
        constraint(3819,"ck_feedback_image_size",()->jdbc.update("INSERT INTO feedback_images(feedback_id,position,content_type,content) VALUES(?,1,'image/png',?)",f,new byte[0]));
        constraint(3819,"ck_feedback_image_size",()->jdbc.update("INSERT INTO feedback_images(feedback_id,position,content_type,content) VALUES(?,1,'image/png',?)",f,new byte[5_242_881]));
        constraint(1452,"fk_feedback_image_feedback",()->jdbc.update("INSERT INTO feedback_images(feedback_id,position,content_type,content) VALUES(?,1,'image/png',?)",Long.MAX_VALUE,new byte[]{1}));
        assertEquals(1,jdbc.update("INSERT INTO feedback_images(feedback_id,position,content_type,content) VALUES(?,1,'image/png',?)",f,new byte[5_242_880]));
        constraint(1062,"uq_feedback_image_position",()->jdbc.update("INSERT INTO feedback_images(feedback_id,position,content_type,content) VALUES(?,1,'image/png',?)",f,new byte[]{1}));
    }
    @Test void qa02_migrateFrom18() throws Exception {
        String schema="qa_feedback_"+UUID.randomUUID().toString().replace("-","");
        try (AutoCloseable dropSchema=()->jdbc.execute("DROP DATABASE IF EXISTS "+schema)) {
            Flyway.configure().dataSource(dataSource).schemas(schema).defaultSchema(schema).createSchemas(true).target("18").load().migrate();
            try(var c=dataSource.getConnection()) {
                String original=c.getCatalog(); c.setCatalog(schema);
                try {
                    var old=new JdbcTemplate(new org.springframework.jdbc.datasource.SingleConnectionDataSource(c,true));
                    old.update("INSERT INTO households(household_code,apartment_code,area_m2,status,created_at,updated_at) VALUES('old','old',50,'ACTIVE',NOW(6),NOW(6))");
                    old.update("INSERT INTO users(role_id,username,password_hash,full_name,status,created_at,updated_at) VALUES((SELECT id FROM roles WHERE code='RESIDENT'),'old','test','test','ACTIVE',NOW(6),NOW(6))");
                    var h=old.queryForList("SELECT * FROM households"); var u=old.queryForList("SELECT * FROM users");
                    Flyway.configure().dataSource(dataSource).schemas(schema).defaultSchema(schema).target("19").load().migrate();
                    assertEquals("19",old.queryForObject("SELECT version FROM flyway_schema_history WHERE success=1 ORDER BY installed_rank DESC LIMIT 1",String.class));
                    assertEquals(h,old.queryForList("SELECT * FROM households")); assertEquals(u,old.queryForList("SELECT * FROM users"));
                    assertEquals(0,old.queryForObject("SELECT COUNT(*) FROM feedback",Integer.class)); assertEquals(0,old.queryForObject("SELECT COUNT(*) FROM feedback_images",Integer.class));
                } finally { c.setCatalog(original); }
            }
        } catch (Exception failure) {
            for (Throwable cause=failure;cause!=null;cause=cause.getCause()) {
                if (cause instanceof java.sql.SQLException sql && (sql.getErrorCode()==1044 || sql.getErrorCode()==1142))
                    Assumptions.abort("BLOCKED qa02: MySQL lacks CREATE DATABASE privilege");
                if (cause.getMessage()!=null && cause.getMessage().toLowerCase(Locale.ROOT).contains("access denied") && cause.getMessage().toLowerCase(Locale.ROOT).contains("database"))
                    Assumptions.abort("BLOCKED qa02: MySQL lacks CREATE DATABASE privilege");
            }
            throw failure;
        }
    }
    @Test void qa03_submitAndAudit() throws Exception {
        var r=send(ra1,"  Bóng đèn hỏng  ",file("images",image("jpeg",5,5)),file("images",image("png",5,5))); long f=id(r); var b=body(r);
        assertEquals("Bóng đèn hỏng",b.get("description").asString()); assertEquals("NEW",b.get("status").asString()); assertTrue(b.get("completedAt").isNull());
        assertEquals(2,b.get("images").size()); assertEquals("image/jpeg",b.get("images").get(0).get("contentType").asString()); assertEquals("image/png",b.get("images").get(1).get("contentType").asString());
        assertEquals(houseA,jdbc.queryForObject("SELECT household_id FROM feedback WHERE id=?",Long.class,f)); assertEquals(a1,jdbc.queryForObject("SELECT created_by FROM feedback WHERE id=?",Long.class,f));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM audit_log WHERE action='FEEDBACK_SUBMITTED' AND entity_type='Feedback' AND entity_id=?",Integer.class,Long.toString(f)));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM audit_log WHERE action='FEEDBACK_SUBMITTED' AND entity_type='Feedback' AND entity_id=? AND actor_user_id=? AND JSON_LENGTH(changes)=2 AND JSON_UNQUOTE(JSON_EXTRACT(changes,'$.householdId'))=? AND JSON_UNQUOTE(JSON_EXTRACT(changes,'$.imageCount'))='2'",Integer.class,Long.toString(f),a1,Long.toString(houseA)));
        var empty=send(ra1,"no image"); status(empty,201); assertEquals(0,body(empty).get("images").size());
    }
    @Test void qa04_rolesAndCsrf() throws Exception {
        var f=send(ra1,"owned",file("images",image("png",5,5))); long fid=id(f), iid=imageId(f);
        int before=count("feedback"), audits=count("audit_log"), images=countImages();
        String[] paths={"/api/v1/resident/feedback","/api/v1/resident/feedback",path(fid,iid),"/api/v1/feedback",adminPath(fid,iid),"/api/v1/feedback/purge"};
        for(int i=0;i<paths.length;i++) {
            boolean post=i==0 || i==5;
            var unauth=post?mvc.perform(post(paths[i]).with(csrf())).andReturn():mvc.perform(get(paths[i])).andReturn(); status(unauth,401);
            var forbidden=post?mvc.perform(post(paths[i]).with(acc).with(csrf())).andReturn():getAs(acc,paths[i]); status(forbidden,403);
            var wrong= i<3?adm:ra1;
            var wrongResult=post?mvc.perform(post(paths[i]).with(wrong).with(csrf())).andReturn():getAs(wrong,paths[i]); status(wrongResult,403);
        }
        status(mvc.perform(multipart(paths[0]).with(ra1).param("description","x")).andReturn(),403);
        status(mvc.perform(post(paths[5]).with(adm)).andReturn(),403);
        code(send(none,"x"),403,"HOUSEHOLD_REQUIRED"); code(getAs(none,paths[1]),403,"HOUSEHOLD_REQUIRED"); code(getAs(none,paths[2]),403,"HOUSEHOLD_REQUIRED");
        assertEquals(before,count("feedback")); assertEquals(audits,count("audit_log")); assertEquals(images,countImages());
    }
    @Test void qa05_ownerAndAdmin() throws Exception {
        var f1=send(ra1,"one",file("images",image("png",5,5))); var f2=send(rb1,"two",file("images",image("jpeg",5,5)));
        long one=id(f1),two=id(f2),i1=imageId(f1),i2=imageId(f2);
        var listA=body(getAs(ra1,"/api/v1/resident/feedback")).get("content"); assertEquals(1,listA.size()); assertEquals(one,listA.get(0).get("id").asLong());
        assertEquals(0,body(getAs(ra2,"/api/v1/resident/feedback")).get("content").size()); var listB=body(getAs(rb1,"/api/v1/resident/feedback")).get("content"); assertEquals(1,listB.size()); assertEquals(two,listB.get(0).get("id").asLong());
        code(getAs(ra2,path(one,i1)),404,"FEEDBACK_NOT_FOUND"); code(getAs(rb1,path(one,i1)),404,"FEEDBACK_NOT_FOUND"); code(getAs(rb1,path(two,i1)),404,"FEEDBACK_NOT_FOUND"); code(getAs(adm,adminPath(two,i1)),404,"FEEDBACK_NOT_FOUND"); code(getAs(adm,adminPath(Long.MAX_VALUE,i2)),404,"FEEDBACK_NOT_FOUND");
        status(getAs(ra1,path(one,i1)),200); status(getAs(adm,adminPath(one,i1)),200); var adminList=body(getAs(adm,"/api/v1/feedback")).get("content"); assertEquals(2,adminList.size()); assertEquals(Set.of(one,two),Set.of(adminList.get(0).get("id").asLong(),adminList.get(1).get("id").asLong()));
    }
    String loginCookie(java.net.http.HttpClient client,String root,String suffix) throws Exception {
        var first=client.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(root+"/api/v1/auth/csrf")).GET().build(),java.net.http.HttpResponse.BodyHandlers.ofString());
        assertEquals(200,first.statusCode());
        String cookie=first.headers().firstValue("Set-Cookie").orElseThrow().split(";",2)[0], token=json.readTree(first.body()).get("token").asString();
        var login=client.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(root+"/api/v1/auth/login")).header("Cookie",cookie).header("X-CSRF-TOKEN",token).header("Content-Type","application/json").POST(java.net.http.HttpRequest.BodyPublishers.ofString("{\"username\":\""+marker+suffix+"\",\"password\":\"test-only-pass\"}")).build(),java.net.http.HttpResponse.BodyHandlers.ofString());
        assertEquals(200,login.statusCode()); return login.headers().firstValue("Set-Cookie").orElseThrow().split(";",2)[0];
    }
    java.net.http.HttpResponse<String> httpGet(java.net.http.HttpClient client,String root,String cookie,String path) throws Exception {
        var uri=java.net.URI.create(root+path); assertEquals(path,uri.getRawPath());
        var request=java.net.http.HttpRequest.newBuilder(uri).header("Cookie",cookie).GET().build();
        var response=client.send(request,java.net.http.HttpResponse.BodyHandlers.ofString());
        assertEquals(path,response.request().uri().getRawPath()); return response;
    }
    @Test void encodedResidentPathsRespectOwner() throws Exception {
        var own=send(ra1,"private",file("images",image("png",5,5))); long f=id(own),i=imageId(own);
        long other=id(send(rb1,"resident b"));
        var client=java.net.http.HttpClient.newHttpClient(); String root="http://127.0.0.1:"+port;
        String bCookie=loginCookie(client,root,"b1");
        jdbc.update("UPDATE users SET household_id=? WHERE id=?",houseA,orphan);
        String orphanCookie=loginCookie(client,root,"orphan"); jdbc.update("UPDATE users SET household_id=NULL WHERE id=?",orphan);
        String adminCookie=loginCookie(client,root,"adm");
        String normal="/api/v1/resident/feedback", encoded="/api/v1/%72esident/feedback", suffix="/"+f+"/images/"+i;
        var plainList=httpGet(client,root,bCookie,normal); var encodedList=httpGet(client,root,bCookie,encoded);
        var plainImage=httpGet(client,root,bCookie,normal+suffix); var encodedImage=httpGet(client,root,bCookie,encoded+suffix);
        var missingList=httpGet(client,root,orphanCookie,encoded); var missingImage=httpGet(client,root,orphanCookie,encoded+suffix);
        var adminList=httpGet(client,root,adminCookie,"/api/v1/feedback");
        assertAll(
            ()->assertEquals(200,plainList.statusCode()), ()->assertEquals(200,encodedList.statusCode()),
            ()->assertEquals(json.readTree(plainList.body()),json.readTree(encodedList.body())),
            ()->assertEquals(1,json.readTree(encodedList.body()).get("content").size()),
            ()->assertEquals(other,json.readTree(encodedList.body()).get("content").get(0).get("id").asLong()),
            ()->assertEquals(404,plainImage.statusCode()), ()->assertEquals(404,encodedImage.statusCode()),
            ()->assertEquals("FEEDBACK_NOT_FOUND",json.readTree(encodedImage.body()).get("code").asString()),
            ()->assertEquals(403,missingList.statusCode()), ()->assertEquals("HOUSEHOLD_REQUIRED",json.readTree(missingList.body()).get("code").asString()),
            ()->assertEquals(403,missingImage.statusCode()), ()->assertEquals("HOUSEHOLD_REQUIRED",json.readTree(missingImage.body()).get("code").asString()),
            ()->assertEquals(200,adminList.statusCode()), ()->assertEquals(2,json.readTree(adminList.body()).get("content").size()),
            ()->assertEquals(Set.of(f,other),Set.of(json.readTree(adminList.body()).get("content").get(0).get("id").asLong(),json.readTree(adminList.body()).get("content").get(1).get("id").asLong()))
        );
    }
    @Test void qa06_paginationAndFilters() throws Exception {
        for(int n=0;n<25;n++) insertFeedback(a1,houseA,"NEW",base.minusSeconds(n/5),null);
        var r=getAs(ra1,"/api/v1/resident/feedback"); status(r,200); assertTrue(r.getResponse().getHeader("Cache-Control").contains("no-store"));
        var b=body(r); assertEquals(20,b.get("size").asInt()); assertEquals(25,b.get("totalElements").asInt()); assertEquals(20,b.get("content").size());
        for(int n=1;n<20;n++) { var previous=b.get("content").get(n-1); var current=b.get("content").get(n); Instant prevTime=Instant.parse(previous.get("createdAt").asString()), currentTime=Instant.parse(current.get("createdAt").asString()); assertTrue(prevTime.isAfter(currentTime) || (prevTime.equals(currentTime) && previous.get("id").asLong()>current.get("id").asLong())); }
        assertEquals(5,body(getAs(ra1,"/api/v1/resident/feedback?page=1")).get("content").size()); var adminResult=getAs(adm,"/api/v1/feedback"); status(adminResult,200); assertTrue(adminResult.getResponse().getHeader("Cache-Control").contains("no-store")); var adminPage=body(adminResult); assertEquals(20,adminPage.get("size").asInt()); assertEquals(20,adminPage.get("content").size()); for(int n=0;n<20;n++) assertEquals(b.get("content").get(n).get("id").asLong(),adminPage.get("content").get(n).get("id").asLong());
        for(String q:List.of("size=0","size=101","householdId=1")) { code(getAs(ra1,"/api/v1/resident/feedback?"+q),400,"INVALID_FILTER"); code(getAs(adm,"/api/v1/feedback?"+q),400,"INVALID_FILTER"); }
    }
    @Test void qa07_imageHeadersAndBytes() throws Exception {
        var r=send(ra1,"two",file("images",image("jpeg",6,5)),file("images",image("png",7,5))); long f=id(r);
        for(int n=0;n<2;n++) {
            var item=body(r).get("images").get(n); long image=item.get("id").asLong(); byte[] stored=jdbc.queryForObject("SELECT content FROM feedback_images WHERE id=?",byte[].class,image);
            for(var result:List.of(getAs(ra1,path(f,image)),getAs(adm,adminPath(f,image)))) {
                status(result,200); assertEquals(item.get("contentType").asString(),result.getResponse().getContentType()); assertEquals("nosniff",result.getResponse().getHeader("X-Content-Type-Options"));
                assertTrue(result.getResponse().getHeader("Cache-Control").contains("no-store")); assertArrayEquals(stored,result.getResponse().getContentAsByteArray());
            }
        }
    }
    @Test void qa08_invalidImageAndMimeSpoof() throws Exception {
        byte[] png=image("png",5,5); byte[] truncated=Arrays.copyOf(png,png.length/2);
        for(byte[] invalid:List.of("text".getBytes(),image("gif",5,5),image("bmp",5,5),new byte[]{(byte)0xff,(byte)0xd8,(byte)0xff,0,1,2},truncated,new byte[0])) {
            int f=count("feedback"),a=count("audit_log"),i=countImages(); code(send(ra1,"bad",new MockMultipartFile("images","a.png","image/png",invalid)),400,"FEEDBACK_IMAGE_INVALID"); assertEquals(f,count("feedback")); assertEquals(a,count("audit_log")); assertEquals(i,countImages());
        }
        var r=send(ra1,"good",new MockMultipartFile("images","x.jpg","image/jpeg",png)); status(r,201); assertEquals("image/png",body(r).get("images").get(0).get("contentType").asString());
    }
    @Test void qa09_inputAndPixelLimits() throws Exception {
        byte[] small=image("png",5,5); byte[] max=Arrays.copyOf(small,5_242_880); byte[] over=Arrays.copyOf(small,5_242_881);
        status(send(ra1,"max",file("images",max)),201); code(send(ra1,"over",file("images",over)),400,"FEEDBACK_IMAGE_TOO_LARGE");
        status(send(ra1,"pixels",file("images",image("png",5000,4000))),201); code(send(ra1,"pixels",file("images",image("png",5000,4001))),400,"FEEDBACK_IMAGE_TOO_LARGE");
        byte[] header=Arrays.copyOf(small,33); java.nio.ByteBuffer.wrap(header,16,8).putInt(30000).putInt(30000); var crc=new java.util.zip.CRC32(); crc.update(header,12,17); java.nio.ByteBuffer.wrap(header,29,4).putInt((int)crc.getValue());
        code(send(ra1,"bomb",file("images",header)),400,"FEEDBACK_IMAGE_TOO_LARGE"); assertEquals(2,count("feedback")); assertEquals(2,count("audit_log")); assertEquals(2,countImages());
    }
    @Test void qa10_encodedSizeLimit() throws Exception {
        var random=new Random(123); var img=new BufferedImage(4300,4300,BufferedImage.TYPE_INT_RGB);
        for(int y=0;y<img.getHeight();y++) for(int x=0;x<img.getWidth();x++) img.setRGB(x,y,random.nextInt());
        byte[] low=jpeg(img,0.1f), high=jpeg(ImageIO.read(new ByteArrayInputStream(low)),0.9f); assertTrue(low.length<5_242_880); assertTrue(high.length>5_242_880);
        code(send(ra1,"noise",file("images",low)),400,"FEEDBACK_IMAGE_TOO_LARGE"); assertEquals(0,count("feedback")); assertEquals(0,count("audit_log")); assertEquals(0,countImages());
    }
    byte[] jpeg(BufferedImage image,float quality) throws Exception {
        var w=ImageIO.getImageWritersByFormatName("jpeg").next(); var bytes=new ByteArrayOutputStream();
        try(var output=new javax.imageio.stream.MemoryCacheImageOutputStream(bytes)) { w.setOutput(output); var p=w.getDefaultWriteParam(); p.setCompressionMode(javax.imageio.ImageWriteParam.MODE_EXPLICIT); p.setCompressionQuality(quality); w.write(null,new javax.imageio.IIOImage(image,null,null),p); output.flush(); } finally { w.dispose(); } return bytes.toByteArray();
    }
    @Test void qa11_imageCountAndParts() throws Exception {
        var good=file("images",image("png",5,5)); var bad=file("images",new byte[]{1});
        code(send(ra1,"four",good,good,good,good),400,"FEEDBACK_TOO_MANY_IMAGES"); assertEquals(0,count("feedback")); assertEquals(0,count("audit_log")); assertEquals(0,countImages());
        var r=send(ra1,"three",good,good,good); long f=id(r); assertEquals(List.of(1,2,3),jdbc.queryForList("SELECT position FROM feedback_images WHERE feedback_id=? ORDER BY position",Integer.class,f));
        code(send(ra1,"bad",good,good,bad),400,"FEEDBACK_IMAGE_INVALID"); code(send(ra1,"wrong",file("image",image("png",5,5))),400,"VALIDATION"); assertEquals(1,count("feedback")); assertEquals(1,count("audit_log")); assertEquals(3,countImages());
    }
    @Test void qa12_descriptionValidation() throws Exception {
        code(send(ra1,null),400,"VALIDATION"); code(send(ra1," \t "),400,"VALIDATION"); code(send(ra1,"x".repeat(2001)),400,"VALIDATION");
        String value="x".repeat(1999)+"😀"; var r=send(ra1,value); status(r,201); assertEquals(value,body(r).get("description").asString());
        var invalid=mvc.perform(post("/api/v1/resident/feedback").with(ra1).with(csrf()).contentType("application/json").content("{}" )).andReturn(); code(invalid,400,"VALIDATION"); assertEquals(1,count("feedback")); assertEquals(1,count("audit_log"));
    }
    @Test void qa13_stripMetadata() throws Exception {
        byte[] jpg=image("jpeg",8,9), png=image("png",7,6); byte[] marker=java.util.HexFormat.of().parseHex("45786966000049492a0008000000010012010300010000000100000000000000"); marker=java.nio.ByteBuffer.allocate(marker.length+8).put(marker).put("QA13-GPS".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1)).array();
        var jpgOut=new ByteArrayOutputStream(); jpgOut.write(jpg,0,2); jpgOut.write(new byte[]{(byte)0xff,(byte)0xe1,0,(byte)(marker.length+2)}); jpgOut.write(marker); jpgOut.write(jpg,2,jpg.length-2);
        var pOut=new ByteArrayOutputStream(); pOut.write(png,0,33); byte[] data="Comment\0QA13-GPS".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1); var d=new DataOutputStream(pOut); d.writeInt(data.length); byte[] type="tEXt".getBytes(); d.write(type); d.write(data); var crc=new java.util.zip.CRC32(); crc.update(type); crc.update(data); d.writeInt((int)crc.getValue()); d.write(png,33,png.length-33);
        var r=send(ra1,"metadata",file("images",jpgOut.toByteArray()),file("images",pOut.toByteArray())); long f=id(r);
        var contents=jdbc.queryForList("SELECT content FROM feedback_images WHERE feedback_id=? ORDER BY position",byte[].class,f);
        for(int n=0;n<2;n++) { byte[] bytes=contents.get(n); String text=new String(bytes,java.nio.charset.StandardCharsets.ISO_8859_1); assertFalse(text.contains("Exif")); assertFalse(text.contains("QA13-GPS")); var decoded=ImageIO.read(new ByteArrayInputStream(bytes)); assertNotNull(decoded); assertEquals(n==0?8:7,decoded.getWidth()); assertEquals(n==0?9:6,decoded.getHeight()); }
    }
    byte[] pngText(byte[] png, String value) throws Exception {
        var out=new ByteArrayOutputStream(); out.write(png,0,33); var d=new DataOutputStream(out);
        byte[] data=("Comment\0"+value).getBytes(java.nio.charset.StandardCharsets.ISO_8859_1), type="tEXt".getBytes();
        d.writeInt(data.length); d.write(type); d.write(data); var crc=new java.util.zip.CRC32(); crc.update(type); crc.update(data); d.writeInt((int)crc.getValue()); d.write(png,33,png.length-33); return out.toByteArray();
    }
    @Test void qa15_inactiveHousehold() throws Exception {
        var r=send(ra1,"old",file("images",image("png",4,4))); long f=id(r),i=imageId(r);
        jdbc.update("UPDATE households SET status='INACTIVE' WHERE id=?",houseA);
        int beforeImages=countImages();
        code(send(ra1,"new",file("images",image("png",4,4))),409,"HOUSEHOLD_INACTIVE"); status(getAs(ra1,"/api/v1/resident/feedback"),200); status(getAs(ra1,path(f,i)),200); assertEquals(1,count("feedback")); assertEquals(1,count("audit_log")); assertEquals(beforeImages,countImages());
    }
    @Test void inactiveCommittedAfterPrecheckIsRejected() throws Exception {
        var target=org.springframework.test.util.AopTestUtils.<vn.edu.se10.bluemoon.feedback.persistence.FeedbackStore>getUltimateTargetObject(feedbackStore);
        var prechecked=new java.util.concurrent.CountDownLatch(1); var proceed=new java.util.concurrent.CountDownLatch(1);
        doAnswer(invocation->{
            prechecked.countDown(); if (!proceed.await(10,java.util.concurrent.TimeUnit.SECONDS)) throw new AssertionError("precheck wait timed out");
            return invocation.callRealMethod();
        }).when(target).householdStatus(houseA,true);
        try (var pool=java.util.concurrent.Executors.newSingleThreadExecutor()) {
            var submission=pool.submit(()->send(ra1,"race"));
            try {
                assertTrue(prechecked.await(10,java.util.concurrent.TimeUnit.SECONDS));
                assertEquals(1,jdbc.update("UPDATE households SET status='INACTIVE' WHERE id=?",houseA));
            } finally { proceed.countDown(); }
            code(submission.get(15,java.util.concurrent.TimeUnit.SECONDS),409,"HOUSEHOLD_INACTIVE");
            assertEquals(0,count("feedback")); assertEquals(0,countImages()); assertEquals(0,count("audit_log"));
        } finally { proceed.countDown(); reset(target); }
    }
    @Test void householdStatusLockHeldUntilSubmitCommits() throws Exception {
        var target=org.springframework.test.util.AopTestUtils.<vn.edu.se10.bluemoon.feedback.persistence.FeedbackStore>getUltimateTargetObject(feedbackStore);
        var locked=new java.util.concurrent.CountDownLatch(1); var proceed=new java.util.concurrent.CountDownLatch(1);
        doAnswer(invocation->{
            Object result=invocation.callRealMethod(); locked.countDown();
            if (!proceed.await(10,java.util.concurrent.TimeUnit.SECONDS)) throw new AssertionError("lock wait timed out");
            return result;
        }).when(target).householdStatus(houseA,true);
        try (var pool=java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var submission=pool.submit(()->send(ra1,"race"));
            try {
                assertTrue(locked.await(10,java.util.concurrent.TimeUnit.SECONDS));
                var started=new java.util.concurrent.CountDownLatch(1);
                var update=pool.submit(()->{ started.countDown(); return jdbc.update("UPDATE households SET status='INACTIVE' WHERE id=?",houseA); });
                assertTrue(started.await(5,java.util.concurrent.TimeUnit.SECONDS));
                assertThrows(java.util.concurrent.TimeoutException.class,()->update.get(300,java.util.concurrent.TimeUnit.MILLISECONDS));
                proceed.countDown(); status(submission.get(15,java.util.concurrent.TimeUnit.SECONDS),201); assertEquals(1,update.get(15,java.util.concurrent.TimeUnit.SECONDS));
            } finally { proceed.countDown(); }
        } finally { proceed.countDown(); reset(target); }
    }
    @Test void qa16_noSensitiveLogs(CapturedOutput output) throws Exception {
        String markerText="QA16-MARKER"; var png=pngText(image("png",5,5),markerText);
        var r=send(ra1,markerText,new MockMultipartFile("images",markerText,"image/png",png)); id(r);
        var bad=send(ra1,"bad",new MockMultipartFile("images",markerText,"image/png",markerText.getBytes())); code(bad,400,"FEEDBACK_IMAGE_INVALID"); assertFalse(bad.getResponse().getContentAsString().contains(markerText));
        var tooLong=send(ra1,markerText.repeat(201)); code(tooLong,400,"VALIDATION"); assertFalse(tooLong.getResponse().getContentAsString().contains(markerText));
        status(getAs(adm,"/api/v1/feedback"),200); status(purge(),200);
        assertFalse(output.getAll().contains(markerText)); assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM audit_log WHERE actor_user_id IN (?,?) AND changes LIKE ?",Integer.class,a1,admin,"%"+markerText+"%"));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM audit_log WHERE actor_user_id=? AND action='FEEDBACK_PURGED' AND JSON_LENGTH(changes)=2 AND JSON_CONTAINS_PATH(changes,'all','$.imagesDeleted','$.descriptionsCleared')",Integer.class,admin));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM audit_log WHERE actor_user_id=? AND action='FEEDBACK_SUBMITTED' AND JSON_LENGTH(changes)=2 AND JSON_CONTAINS_PATH(changes,'all','$.householdId','$.imageCount')",Integer.class,a1));
    }
    @Test void qa17_auditRollback() throws Exception {
        var target=org.springframework.test.util.AopTestUtils.<AuditService>getUltimateTargetObject(audit);
        doThrow(new IllegalStateException("audit failure")).when(target).record(eq(a1),eq("FEEDBACK_SUBMITTED"),eq("Feedback"),anyString(),anyMap());
        status(send(ra1,"x",file("images",image("png",5,5))),500); assertEquals(0,count("feedback")); assertEquals(0,count("audit_log")); assertEquals(0,countImages());
        verify(target).record(eq(a1),eq("FEEDBACK_SUBMITTED"),eq("Feedback"),anyString(),anyMap());
        reset(target); long f=insertFeedback(a1,houseA,"COMPLETED",base.minus(Duration.ofDays(500)),base.minus(Duration.ofDays(400))); insertImage(f);
        doThrow(new IllegalStateException("audit failure")).when(target).record(eq(admin),eq("FEEDBACK_PURGED"),eq("Feedback"),isNull(),anyMap());
        status(purge(),500); verify(target).record(eq(admin),eq("FEEDBACK_PURGED"),eq("Feedback"),isNull(),anyMap()); assertEquals("desc",jdbc.queryForObject("SELECT description FROM feedback WHERE id=?",String.class,f)); assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM feedback_images WHERE feedback_id=?",Integer.class,f));
    }
    @Test void qa18_imageRetention() throws Exception {
        Instant cutoff=base.minus(Duration.ofDays(90)); long[] fs=new long[5],is=new long[5];
        for(int n=0;n<3;n++) fs[n]=insertFeedback(a1,houseA,"COMPLETED",base.minus(Duration.ofDays(800)),cutoff.plusSeconds(1-n));
        fs[3]=insertFeedback(a1,houseA,"NEW",base.minus(Duration.ofDays(800)),null); fs[4]=insertFeedback(a1,houseA,"IN_PROGRESS",base.minus(Duration.ofDays(800)),null);
        for(int n=0;n<5;n++) is[n]=insertImage(fs[n]);
        var result=purge(); status(result,200); assertEquals(2,body(result).get("imagesDeleted").asInt()); assertEquals(0,body(result).get("descriptionsCleared").asInt());
        for(int n=0;n<5;n++) { var image=getAs(adm,adminPath(fs[n],is[n])); if(n==1||n==2) code(image,404,"FEEDBACK_NOT_FOUND"); else status(image,200); assertEquals("desc",jdbc.queryForObject("SELECT description FROM feedback WHERE id=?",String.class,fs[n])); }
    }
    @Test void qa19_descriptionRetention() throws Exception {
        when(clock.instant()).thenReturn(Instant.parse("2024-02-28T18:00:00Z"));
        Instant cutoff=Instant.parse("2023-02-27T18:00:00Z"); long[] f=new long[3];
        for(int n=0;n<3;n++) f[n]=insertFeedback(a1,houseA,"COMPLETED",Instant.parse("2022-01-01T00:00:00Z"),cutoff.plusSeconds(1-n));
        var first=purge(); status(first,200); assertEquals(2,body(first).get("descriptionsCleared").asInt()); assertEquals("desc",jdbc.queryForObject("SELECT description FROM feedback WHERE id=?",String.class,f[0]));
        assertNull(jdbc.queryForObject("SELECT description FROM feedback WHERE id=?",String.class,f[1])); assertNull(jdbc.queryForObject("SELECT description FROM feedback WHERE id=?",String.class,f[2]));
        var listed=body(getAs(adm,"/api/v1/feedback")).get("content"); assertEquals(3,listed.size()); for (var item:listed) { long listedId=item.get("id").asLong(); assertEquals(listedId!=f[0],item.get("description").isNull()); } var second=purge(); assertEquals(0,body(second).get("imagesDeleted").asInt()); assertEquals(0,body(second).get("descriptionsCleared").asInt());
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM audit_log WHERE actor_user_id=? AND action='FEEDBACK_PURGED' AND JSON_UNQUOTE(JSON_EXTRACT(changes,'$.descriptionsCleared'))='2' AND JSON_UNQUOTE(JSON_EXTRACT(changes,'$.imagesDeleted'))='0'",Integer.class,admin));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM audit_log WHERE actor_user_id=? AND action='FEEDBACK_PURGED' AND JSON_UNQUOTE(JSON_EXTRACT(changes,'$.descriptionsCleared'))='0' AND JSON_UNQUOTE(JSON_EXTRACT(changes,'$.imagesDeleted'))='0'",Integer.class,admin));
    }
    @Test void qa20_blobIntegrity() throws Exception {
        var img=new BufferedImage(2200,2200,BufferedImage.TYPE_BYTE_GRAY); var random=new Random(42); byte[] pixels=((java.awt.image.DataBufferByte)img.getRaster().getDataBuffer()).getData(); random.nextBytes(pixels);
        var out=new ByteArrayOutputStream(); ImageIO.write(img,"png",out); var r=send(ra1,"large",file("images",out.toByteArray())); long f=id(r),i=imageId(r);
        int length=jdbc.queryForObject("SELECT LENGTH(content) FROM feedback_images WHERE id=?",Integer.class,i); assertTrue(length>4_000_000 && length<=5_242_880);
        var downloaded=getAs(adm,adminPath(f,i)); status(downloaded,200); byte[] bytes=downloaded.getResponse().getContentAsByteArray(); String digest=java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes)); assertEquals(digest,jdbc.queryForObject("SELECT SHA2(content,256) FROM feedback_images WHERE id=?",String.class,i));
    }
    @Test void qa21_realMultipartLimits() throws Exception {
        var client=java.net.http.HttpClient.newHttpClient(); String root="http://127.0.0.1:"+port;
        var csrf1=client.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(root+"/api/v1/auth/csrf")).GET().build(),java.net.http.HttpResponse.BodyHandlers.ofString()); assertEquals(200,csrf1.statusCode());
        String cookie=csrf1.headers().firstValue("Set-Cookie").orElseThrow().split(";",2)[0], token=json.readTree(csrf1.body()).get("token").asString();
        var login=client.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(root+"/api/v1/auth/login")).header("Cookie",cookie).header("X-CSRF-TOKEN",token).header("Content-Type","application/json").POST(java.net.http.HttpRequest.BodyPublishers.ofString("{\"username\":\""+marker+"a1\",\"password\":\"test-only-pass\"}")).build(),java.net.http.HttpResponse.BodyHandlers.ofString()); assertEquals(200,login.statusCode());
        cookie=login.headers().firstValue("Set-Cookie").orElseThrow().split(";",2)[0];
        var csrf2=client.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(root+"/api/v1/auth/csrf")).header("Cookie",cookie).GET().build(),java.net.http.HttpResponse.BodyHandlers.ofString()); token=json.readTree(csrf2.body()).get("token").asString();
        byte[] max=Arrays.copyOf(image("png",5,5),5_242_880), over=Arrays.copyOf(max,5_242_881);
        var ok=httpUpload(client,root,cookie,token,"Tiếng Việt",List.of(max,max,max)); assertEquals(201,ok.statusCode(),ok.body()); assertEquals("Tiếng Việt",json.readTree(ok.body()).get("description").asString());
        var tooLarge=httpUpload(client,root,cookie,token,"too large",List.of(over)); assertEquals(400,tooLarge.statusCode(),tooLarge.body()); assertEquals("UPLOAD_TOO_LARGE",json.readTree(tooLarge.body()).get("code").asString());
        var requestTooLarge=httpUpload(client,root,cookie,token,"too large",List.of(max,max,max,max)); assertEquals(400,requestTooLarge.statusCode(),requestTooLarge.body()); assertEquals("UPLOAD_TOO_LARGE",json.readTree(requestTooLarge.body()).get("code").asString()); assertEquals(1,count("feedback")); assertEquals(3,countImages()); assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM audit_log WHERE actor_user_id=? AND action='FEEDBACK_SUBMITTED'",Integer.class,a1));
    }
    java.net.http.HttpResponse<String> httpUpload(java.net.http.HttpClient client,String root,String cookie,String token,String text,List<byte[]> files) throws Exception {
        String boundary="feedback-boundary"; var out=new ByteArrayOutputStream();
        out.write(("--"+boundary+"\r\nContent-Disposition: form-data; name=\"description\"\r\nContent-Type: text/plain; charset=UTF-8\r\n\r\n"+text+"\r\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        for(byte[] file:files) { out.write(("--"+boundary+"\r\nContent-Disposition: form-data; name=\"images\"; filename=\"x.png\"\r\nContent-Type: image/png\r\n\r\n").getBytes(java.nio.charset.StandardCharsets.UTF_8)); out.write(file); out.write("\r\n".getBytes()); }
        out.write(("--"+boundary+"--\r\n").getBytes());
        var request=java.net.http.HttpRequest.newBuilder(java.net.URI.create(root+"/api/v1/resident/feedback")).header("Cookie",cookie).header("X-CSRF-TOKEN",token).header("Content-Type","multipart/form-data; boundary="+boundary).POST(java.net.http.HttpRequest.BodyPublishers.ofByteArray(out.toByteArray())).build();
        return client.send(request,java.net.http.HttpResponse.BodyHandlers.ofString());
    }
    @Test void qa22_rateLimitRollingWindow() throws Exception {
        code(send(ra1,"bad",file("images",new byte[]{1})),400,"FEEDBACK_IMAGE_INVALID"); code(send(ra1,"  "),400,"VALIDATION"); var f=file("images",image("png",3,3)); code(send(ra1,"bad",f,f,f,f),400,"FEEDBACK_TOO_MANY_IMAGES");
        assertEquals(0,count("feedback")); assertEquals(0,count("audit_log")); assertEquals(0,countImages());
        for(int n=0;n<10;n++) status(send(ra1,"valid"),201);
        code(send(ra1,"eleventh"),429,"FEEDBACK_RATE_LIMITED"); assertEquals(10,count("feedback")); assertEquals(10,count("audit_log"));
        status(send(ra2,"other"),201);
        when(clock.instant()).thenReturn(base.plus(Duration.ofHours(24)).minusSeconds(1)); code(send(ra1,"just inside"),429,"FEEDBACK_RATE_LIMITED"); assertEquals(11,count("feedback"));
        when(clock.instant()).thenReturn(base.plus(Duration.ofHours(24))); status(send(ra1,"exact boundary"),201);
        when(clock.instant()).thenReturn(base.plus(Duration.ofHours(24)).plusSeconds(1)); status(send(ra1,"after"),201); assertEquals(13,count("feedback"));
    }
    @Test void qa23_simultaneousSubmissions() throws Exception {
        try(var executor=java.util.concurrent.Executors.newFixedThreadPool(2)) {
            for(int round=0;round<20;round++) {
                jdbc.update("DELETE FROM audit_log WHERE actor_user_id=? AND action='FEEDBACK_SUBMITTED'",a1); jdbc.update("DELETE FROM feedback WHERE created_by=?",a1);
                for(int n=0;n<9;n++) insertFeedback(a1,houseA,"NEW",base,null);
                var start=new java.util.concurrent.CountDownLatch(1); java.util.concurrent.Callable<Integer> task=()->{ start.await(); return send(ra1,"parallel").getResponse().getStatus(); };
                var one=executor.submit(task); var two=executor.submit(task); start.countDown();
                assertEquals(Set.of(201,429),Set.of(one.get(30,java.util.concurrent.TimeUnit.SECONDS),two.get(30,java.util.concurrent.TimeUnit.SECONDS))); assertEquals(10,count("feedback"));
            }
        }
    }
    @Test void qa24_movingHouseholdKeepsOwnership() throws Exception {
        var r=send(ra1,"old household",file("images",image("png",5,5))); long f=id(r),i=imageId(r);
        jdbc.update("UPDATE users SET household_id=? WHERE id=?",houseB,a1);
        var list=getAs(ra1,"/api/v1/resident/feedback"); status(list,200); assertEquals(1,body(list).get("content").size()); assertEquals(f,body(list).get("content").get(0).get("id").asLong()); assertEquals(marker+"a",body(list).get("content").get(0).get("householdCode").asString());
        status(getAs(ra1,path(f,i)),200); assertEquals(0,body(getAs(rb1,"/api/v1/resident/feedback")).get("content").size()); code(getAs(rb1,path(f,i)),404,"FEEDBACK_NOT_FOUND");
    }
}
