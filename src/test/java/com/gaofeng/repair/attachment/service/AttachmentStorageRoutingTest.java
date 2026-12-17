package com.gaofeng.repair.attachment.service;
import com.gaofeng.repair.access.mapper.AccessMapper;
import com.gaofeng.repair.access.service.RepairAccess;
import com.gaofeng.repair.asset.service.AssetService;
import com.gaofeng.repair.attachment.domain.Attachment;
import com.gaofeng.repair.attachment.mapper.AttachmentMapper;
import com.gaofeng.repair.common.IdempotencyService;
import com.gaofeng.repair.procurement.mapper.ProcurementMapper;
import com.gaofeng.repair.ticket.service.TicketAccess;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import java.nio.file.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class AttachmentStorageRoutingTest {
    @TempDir Path root;
    RemotePrivateStorage cloud=mock(RemotePrivateStorage.class);
    AttachmentService service() {
        when(cloud.backend()).thenReturn("OSS");
        var beans=new DefaultListableBeanFactory();beans.registerSingleton("cloud",cloud);
        return new AttachmentService(mock(AttachmentMapper.class),mock(AccessMapper.class),mock(RepairAccess.class),
            mock(AssetService.class),mock(TicketAccess.class),mock(IdempotencyService.class),mock(ProcurementMapper.class),
            root.toString(),"OSS",beans.getBeanProvider(RemotePrivateStorage.class));
    }
    Attachment attachment(String backend,String key) {var image=new Attachment();image.setStorageBackend(backend);image.setObjectKey(key);return image;}
    @Test void switchingToOssKeepsOldLocalImagesReadableAndLocalDeletionStaysLocal() throws Exception {
        var service=service();String key="00000000-0000-0000-0000-000000000001.png";Files.write(root.resolve(key),new byte[]{1,2,3});
        var old=attachment("LOCAL",key);assertThat(service.bytes(old)).containsExactly(1,2,3);
        assertThat(service.deletePrivateObject(old)).isTrue();assertThat(Files.exists(root.resolve(key))).isFalse();
        verify(cloud,never()).read(anyString());verify(cloud,never()).delete(anyString());
    }
    @Test void cloudReadsAndDeletesUseRecordedObjectReference() {
        var service=service();var image=attachment("OSS","old-bucket/old-prefix/00000000-0000-0000-0000-000000000001.png");
        when(cloud.read(image.getObjectKey())).thenReturn(new byte[]{7,8});
        assertThat(service.bytes(image)).containsExactly(7,8);assertThat(service.deletePrivateObject(image)).isTrue();
        verify(cloud).delete(image.getObjectKey());
    }
    @Test void failedCloudDeletionRemainsRetryable() {
        var service=service();var image=attachment("OSS","bucket/prefix/id.png");
        doThrow(new IllegalStateException("unavailable")).when(cloud).delete(image.getObjectKey());
        assertThat(service.deletePrivateObject(image)).isFalse();
    }
}
