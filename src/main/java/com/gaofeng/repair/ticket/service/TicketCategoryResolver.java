package com.gaofeng.repair.ticket.service;

import com.gaofeng.repair.asset.mapper.AssetMapper;
import com.gaofeng.repair.common.RepairException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** Store-entered text is the ticket snapshot; an internal row preserves legacy foreign keys. */
@Component @RequiredArgsConstructor
public class TicketCategoryResolver {
    private final AssetMapper assets;
    public record Resolved(Long id,String name) {}
    public Resolved resolve(String name,String legacyId) {
        if(name!=null) {
            if(name.isBlank() || name.length()>128) throw RepairException.invalid("请填写维修类别，不超过 128 字");
            var internal=assets.storeReportedCategory();
            if(internal==null) throw new RepairException(503,"CATEGORY_STORAGE_UNAVAILABLE","报修信息存储尚未就绪，请联系管理员检查升级状态");
            return new Resolved(internal.getId(),name.strip());
        }
        // Compatibility for an older client during rollout; new clients never need this list.
        if(legacyId==null || !legacyId.matches("[1-9][0-9]{0,17}")) throw RepairException.invalid("请填写本次维修类别");
        var category=assets.category(Long.parseLong(legacyId));
        if(category==null || !"ACTIVE".equals(category.getStatus())) throw RepairException.invalid("原报修分类已停用，请刷新页面并填写本次维修类别");
        return new Resolved(category.getId(),category.getName());
    }
}
