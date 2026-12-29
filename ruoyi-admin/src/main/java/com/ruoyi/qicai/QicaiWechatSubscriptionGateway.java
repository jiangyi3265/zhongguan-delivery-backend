package com.ruoyi.qicai;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import com.fasterxml.jackson.databind.*;
import com.ruoyi.qicai.payment.WechatPayProperties;
import org.springframework.stereotype.Component;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;

/** Only calls WeChat's fixed HTTPS endpoints. Credentials and provider bodies are never logged. */
@Component
public class QicaiWechatSubscriptionGateway {
    private final WechatPayProperties properties;
    private final RestTemplate http;
    private final ObjectMapper json=new ObjectMapper();
    private String cachedToken;private long validUntil;
    public QicaiWechatSubscriptionGateway(WechatPayProperties properties) {
        this.properties=properties;
        SimpleClientHttpRequestFactory factory=new SimpleClientHttpRequestFactory();factory.setConnectTimeout(3000);factory.setReadTimeout(5000);http=new RestTemplate(factory);
    }
    public boolean configured() {try {Path p=Paths.get(properties.getAppSecretFile());return properties.getAppId().matches("wx[0-9a-fA-F]{16}") && Files.isRegularFile(p) && Files.size(p)>0 && Files.size(p)<=4096;}catch(Exception ex){return false;}}
    private synchronized String token() throws Exception {
        if(cachedToken!=null && System.currentTimeMillis()<validUntil)return cachedToken;
        if(!configured())throw new IllegalStateException("NOT_CONFIGURED");
        String secret=new String(Files.readAllBytes(Paths.get(properties.getAppSecretFile())),StandardCharsets.UTF_8).trim();
        Map<String,Object> request=new LinkedHashMap<>();request.put("grant_type","client_credential");request.put("appid",properties.getAppId());request.put("secret",secret);request.put("force_refresh",false);
        JsonNode response=json.readTree(http.postForObject("https://api.weixin.qq.com/cgi-bin/stable_token",request,String.class));
        String value=response.path("access_token").asText("");
        if(response.path("errcode").asInt(0)!=0 || !value.matches("[A-Za-z0-9_\\-]{10,1024}"))throw new IllegalStateException("TOKEN_UNAVAILABLE");
        cachedToken=value;validUntil=System.currentTimeMillis()+Math.max(1,response.path("expires_in").asInt(7200)-120)*1000L;return value;
    }
    public synchronized void invalidateToken(){cachedToken=null;validUntil=0;}
    public int send(Map<String,Object> message) {
        final String token;
        try {token=token();}catch(Exception ex){return -9001;}
        try {
            JsonNode response=json.readTree(http.postForObject("https://api.weixin.qq.com/cgi-bin/message/subscribe/send?access_token="+token,message,String.class));
            if(!response.has("errcode"))return -9002;
            return response.path("errcode").asInt(-9002);
        }catch(Exception ex){return -9002;}
    }
}
