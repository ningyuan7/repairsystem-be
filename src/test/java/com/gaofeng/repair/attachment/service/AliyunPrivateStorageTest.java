package com.gaofeng.repair.attachment.service;
import com.aliyun.oss.OSS;
import com.aliyun.oss.model.*;
import com.gaofeng.repair.common.RepairException;
import com.gaofeng.storage.ImageSanitizer;
import org.junit.jupiter.api.Test;
import java.io.ByteArrayInputStream;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class AliyunPrivateStorageTest {
    OSS client=mock(OSS.class);
    AliyunPrivateStorage store=new AliyunPrivateStorage(client,"repair-test-bucket","repair-private/");
    String filename="00000000-0000-0000-0000-000000000001.png";
    @Test void objectReferencePreservesBucketAndActualPrefix() {
        assertThat(store.objectKey(filename)).isEqualTo("repair-test-bucket/repair-private/"+filename);
        store.delete("previous-bucket/old-prefix/"+filename);
        verify(client).deleteObject("previous-bucket","old-prefix/"+filename);
    }
    @Test void uploadedObjectIsPrivateAndCarriesContentMetadata() throws Exception {
        byte[] data={1,2,3};store.put(store.objectKey(filename),data,"image/png");
        var capture=org.mockito.ArgumentCaptor.forClass(PutObjectRequest.class);verify(client).putObject(capture.capture());
        var request=capture.getValue();assertThat(request.getBucketName()).isEqualTo("repair-test-bucket");
        assertThat(request.getMetadata().getContentLength()).isEqualTo(3);
        assertThat(request.getMetadata().getContentType()).isEqualTo("image/png");
        assertThat(request.getMetadata().getRawMetadata().get("x-oss-object-acl")).isEqualTo("private");
        assertThat(request.getInputStream().readAllBytes()).containsExactly(data);
    }
    @Test void readsCloseTheOssObjectAndEnforceSizeLimit() {
        OSSObject object=new OSSObject();object.setObjectContent(new ByteArrayInputStream(new byte[]{1,2,3}));
        var metadata=new ObjectMetadata();metadata.setContentLength(3);object.setObjectMetadata(metadata);
        when(client.getObject("repair-test-bucket","repair-private/"+filename)).thenReturn(object);
        assertThat(store.read(store.objectKey(filename))).containsExactly(1,2,3);
        metadata.setContentLength(ImageSanitizer.MAX_BYTES+1L);
        assertThatThrownBy(()->store.read(store.objectKey(filename))).isInstanceOf(RepairException.class);
    }
    @Test void cloudErrorsDoNotExposeCredentialsOrProviderDetails() {
        when(client.getObject(anyString(),anyString())).thenThrow(new RuntimeException("secret=fixture-private-value"));
        assertThatThrownBy(()->store.read(store.objectKey(filename))).isInstanceOf(RepairException.class)
            .hasMessageNotContaining("fixture-private-value");
    }
    @Test void badKeysAreRejectedWithoutCloudCalls() {
        for(String key:new String[]{"../escape","bucket/prefix/../../escape.png","https://example.com/photo.png","bucket/prefix/other.txt"})
            assertThatThrownBy(()->store.delete(key)).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(client);
    }
    @Test void onlyOfficialHttpsEndpointsAndDedicatedPrefixesAreAccepted() {
        AliyunPrivateStorage.validateEndpoint("https://oss-cn-guangzhou.aliyuncs.com");
        for(String endpoint:new String[]{"http://oss-cn-guangzhou.aliyuncs.com","https://evil.example.com","https://bucket.oss-cn-guangzhou.aliyuncs.com","https://oss-cn-guangzhou.aliyuncs.com/path"})
            assertThatThrownBy(()->AliyunPrivateStorage.validateEndpoint(endpoint)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->AliyunPrivateStorage.validatePrefix("../")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->AliyunPrivateStorage.validatePrefix("")).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void clientCanInitializeOnJava21WithoutNetworkAccess() {
        var configured=new AliyunPrivateStorage("https://oss-cn-guangzhou.aliyuncs.com","cn-guangzhou","repair-test-bucket","fixture-id","fixture-secret","repair-private/");
        configured.close();
    }
}
