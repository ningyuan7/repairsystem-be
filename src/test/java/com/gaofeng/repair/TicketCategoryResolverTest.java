package com.gaofeng.repair;
import com.gaofeng.repair.asset.domain.Category;
import com.gaofeng.repair.asset.mapper.AssetMapper;
import com.gaofeng.repair.common.RepairException;
import com.gaofeng.repair.ticket.service.TicketCategoryResolver;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class TicketCategoryResolverTest {
    AssetMapper assets=mock(AssetMapper.class);
    TicketCategoryResolver resolver=new TicketCategoryResolver(assets);
    @Test void newReportNeedsNoHeadquartersCategoryAndKeepsEnteredText() {
        Category internal=new Category();internal.setId(99L);when(assets.storeReportedCategory()).thenReturn(internal);
        var result=resolver.resolve("  后厨水管漏水  ",null);
        assertThat(result.id()).isEqualTo(99L);assertThat(result.name()).isEqualTo("后厨水管漏水");
        verify(assets,never()).category(anyLong());verify(assets,never()).categories(anyBoolean());
    }
    @Test void eachReportKeepsItsOwnCategory() {
        Category internal=new Category();internal.setId(99L);when(assets.storeReportedCategory()).thenReturn(internal);
        assertThat(resolver.resolve("灯具损坏",null).name()).isEqualTo("灯具损坏");
        assertThat(resolver.resolve("收银设备故障",null).name()).isEqualTo("收银设备故障");
    }
    @Test void blankMissingAndOverlongInputAreRejectedBeforeStorage() {
        for(String input:new String[]{"", "  ", "类".repeat(129)})
            assertThatThrownBy(()->resolver.resolve(input,null)).isInstanceOf(RepairException.class);
        assertThatThrownBy(()->resolver.resolve(null,null)).isInstanceOf(RepairException.class);
        verifyNoInteractions(assets);
    }
    @Test void oldClientsStillProduceSnapshotText() {
        Category category=new Category();category.setId(7L);category.setName("旧制冷分类");category.setStatus("ACTIVE");when(assets.category(7L)).thenReturn(category);
        assertThat(resolver.resolve(null,"7").name()).isEqualTo("旧制冷分类");
    }
    @Test void disabledLegacyCategoryIsRejected() {
        Category category=new Category();category.setStatus("DISABLED");when(assets.category(7L)).thenReturn(category);
        assertThatThrownBy(()->resolver.resolve(null,"7")).isInstanceOf(RepairException.class);
    }
    @Test void missingMigrationReportsUnavailableRatherThanSilentlyLosingText() {
        assertThatThrownBy(()->resolver.resolve("新故障",null)).isInstanceOf(RepairException.class).extracting("status").isEqualTo(503);
    }
}
