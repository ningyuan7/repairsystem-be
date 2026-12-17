package com.gaofeng.repair.attachment.service;

/** Private object operations. Authorization remains in AttachmentService, not in cloud URLs. */
public interface RemotePrivateStorage {
    String backend();
    String objectKey(String filename);
    void put(String key,byte[] bytes,String contentType);
    byte[] read(String key);
    void delete(String key);
}
