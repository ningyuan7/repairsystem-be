package com.gaofeng.repair.attachment.service;

import com.aliyun.oss.*;
import com.aliyun.oss.common.auth.DefaultCredentialProvider;
import com.aliyun.oss.common.comm.SignVersion;
import com.aliyun.oss.model.*;
import com.gaofeng.repair.common.RepairException;
import com.gaofeng.storage.ImageSanitizer;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import java.io.*;
import java.net.URI;

@Component
@ConditionalOnProperty(name="repair.storage.backend",havingValue="OSS")
public class AliyunPrivateStorage implements RemotePrivateStorage {
    private final OSS client;
    private final String bucket,prefix;
    public AliyunPrivateStorage(@Value("${repair.storage.oss.endpoint:}") String endpoint,
            @Value("${repair.storage.oss.region:}") String region,
            @Value("${repair.storage.oss.bucket:}") String bucket,
            @Value("${repair.storage.oss.access-key-id:}") String keyId,
            @Value("${repair.storage.oss.access-key-secret:}") String keySecret,
            @Value("${repair.storage.oss.prefix:repair-private/}") String prefix) {
        this.bucket=validateBucket(bucket);this.prefix=validatePrefix(prefix);
        validateEndpoint(endpoint);
        if(!region.matches("[a-z0-9-]{3,40}") || keyId.isBlank() || keySecret.isBlank())
            throw new IllegalArgumentException("OSS requires region and access credentials; configure them on the server");
        var config=new ClientBuilderConfiguration();config.setSignatureVersion(SignVersion.V4);
        config.setConnectionTimeout(5000);config.setSocketTimeout(15000);config.setConnectionRequestTimeout(5000);
        config.setMaxConnections(10);config.setMaxErrorRetry(1);config.setRedirectEnable(false);
        this.client=OSSClientBuilder.create().endpoint(endpoint).region(region)
            .credentialsProvider(new DefaultCredentialProvider(keyId,keySecret)).clientConfiguration(config).build();
    }
    AliyunPrivateStorage(OSS client,String bucket,String prefix) {
        this.client=client;this.bucket=validateBucket(bucket);this.prefix=validatePrefix(prefix);
    }
    public String backend(){return "OSS";}
    public String objectKey(String filename) {
        if(!filename.matches("[a-f0-9-]{36}\\.(png|jpg)")) throw new IllegalArgumentException("Invalid attachment filename");
        return bucket+"/"+prefix+filename;
    }
    public void put(String key,byte[] bytes,String type) {
        String[] object=split(key);
        var metadata=new ObjectMetadata();metadata.setContentLength(bytes.length);metadata.setContentType(type);
        metadata.setCacheControl("no-store");metadata.setHeader("x-oss-object-acl","private");
        try(var input=new ByteArrayInputStream(bytes)) {
            client.putObject(new PutObjectRequest(object[0],object[1],input,metadata));
        } catch(Exception ex) { throw unavailable(); }
    }
    public byte[] read(String key) {
        String[] object=split(key);
        try(OSSObject found=client.getObject(object[0],object[1])) {
            if(found.getObjectMetadata().getContentLength()>ImageSanitizer.MAX_BYTES) throw unavailable();
            byte[] bytes=found.getObjectContent().readNBytes(ImageSanitizer.MAX_BYTES+1);
            if(bytes.length>ImageSanitizer.MAX_BYTES) throw unavailable();
            return bytes;
        } catch(Exception ex) { throw unavailable(); }
    }
    public void delete(String key) {
        String[] object=split(key);
        try { client.deleteObject(object[0],object[1]); } catch(Exception ex) { throw unavailable(); }
    }
    private static String[] split(String key) {
        if(key==null || key.length()>512) throw new IllegalArgumentException("Invalid OSS object reference");
        int slash=key.indexOf('/');if(slash<1) throw new IllegalArgumentException("Missing bucket reference");
        String bucket=validateBucket(key.substring(0,slash)),path=key.substring(slash+1);
        if(!path.matches("(?:[A-Za-z0-9_-]+/)+[a-f0-9-]{36}\\.(png|jpg)"))
            throw new IllegalArgumentException("Invalid OSS object path");
        return new String[]{bucket,path};
    }
    static String validateBucket(String value) {
        if(value==null || !value.matches("[a-z0-9][a-z0-9-]{1,61}[a-z0-9]")) throw new IllegalArgumentException("Invalid OSS bucket");
        return value;
    }
    static String validatePrefix(String value) {
        if(value==null || value.length()>128 || !value.matches("(?:[A-Za-z0-9_-]+/)+"))
            throw new IllegalArgumentException("OSS prefix must be a dedicated nonempty folder ending in /");
        return value;
    }
    static void validateEndpoint(String value) {
        URI uri;
        try { uri=URI.create(value); } catch(Exception ex){throw new IllegalArgumentException("Invalid OSS HTTPS endpoint");}
        if(!"https".equals(uri.getScheme()) || uri.getHost()==null || !uri.getHost().matches("oss-[a-z0-9-]+\\.aliyuncs\\.com")
                || uri.getPort()!=-1 || uri.getUserInfo()!=null || uri.getQuery()!=null || uri.getFragment()!=null
                || !(uri.getPath().isEmpty() || uri.getPath().equals("/")))
            throw new IllegalArgumentException("Use an official OSS HTTPS endpoint without bucket or path");
    }
    private static RepairException unavailable(){return new RepairException(503,"STORAGE_UNAVAILABLE","图片存储服务暂不可用，请重试或联系管理员检查 OSS 配置");}
    @PreDestroy public void close(){client.shutdown();}
}
