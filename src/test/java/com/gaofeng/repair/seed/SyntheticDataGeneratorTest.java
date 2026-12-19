package com.gaofeng.repair.seed;

import com.gaofeng.repair.ticket.domain.TicketStatus;
import com.gaofeng.storage.ImageSanitizer;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.time.temporal.ChronoUnit;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class SyntheticDataGeneratorTest {

    private static final String TEST_DEMO_PASSWORD = "SeedUnitTestPass2026!";

    @Test
    void minimalJpegIsValidDecodableAndAcceptedByImageSanitizer() throws Exception {
        byte[] jpeg = MinimalJpegGenerator.generateMinimalJpeg("WX1-1");
        assertThat(jpeg.length).isGreaterThan(100);
        // JPEG SOI (FF D8) and EOI (FF D9)
        assertThat(jpeg[0] & 0xFF).isEqualTo(0xFF);
        assertThat(jpeg[1] & 0xFF).isEqualTo(0xD8);
        assertThat(jpeg[jpeg.length - 2] & 0xFF).isEqualTo(0xFF);
        assertThat(jpeg[jpeg.length - 1] & 0xFF).isEqualTo(0xD9);

        BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(jpeg));
        assertThat(decoded).isNotNull();
        assertThat(decoded.getWidth()).isPositive();
        assertThat(decoded.getHeight()).isPositive();

        ImageSanitizer sanitizer = new ImageSanitizer();
        ImageSanitizer.Image sanitized = sanitizer.sanitize(jpeg, "image/jpeg");
        assertThat(sanitized.extension()).isEqualTo(".jpg");
        assertThat(sanitized.contentType()).isEqualTo("image/jpeg");
    }

    @Test
    void sameSeedProducesDeterministicDatasetAndDifferentSeedDiffers() throws Exception {
        ReviewPolicy policy = ReviewPolicy.load(ReviewPolicy.defaultPolicyPath());
        SyntheticDataGenerator generator = new SyntheticDataGenerator(policy);

        SyntheticDataset first = generator.generate(20261217L, null, null, TEST_DEMO_PASSWORD);
        SyntheticDataset second = generator.generate(20261217L, null, null, TEST_DEMO_PASSWORD);
        SyntheticDataset different = generator.generate(20261218L, null, null, TEST_DEMO_PASSWORD);

        assertThat(first.tableCounts()).isEqualTo(second.tableCounts());
        assertThat(first.contentDigest()).isEqualTo(second.contentDigest());
        assertThat(first.contentDigest()).isNotEqualTo(different.contentDigest());
    }

    @Test
    void datasetMeetsScaleDistributionRoleAccountsAndAllSixInvariants() throws Exception {
        ReviewPolicy policy = ReviewPolicy.load(ReviewPolicy.defaultPolicyPath());
        SyntheticDataGenerator generator = new SyntheticDataGenerator(policy);
        SyntheticDataset dataset = generator.generate(policy.defaultSeed(), null, null, TEST_DEMO_PASSWORD);

        // 1. 规模与账号覆盖
        assertThat(dataset.stores()).hasSize(15);
        assertThat(dataset.stores()).allMatch(s -> "ACTIVE".equals(s.status()));
        Set<String> regions = dataset.stores().stream().map(SyntheticDataset.StoreRow::region).collect(Collectors.toSet());
        assertThat(regions.size()).isBetween(3, 4);

        long hqCount = dataset.members().stream().filter(m -> "HQ_ADMIN".equals(m.role())).count();
        long managerCount = dataset.members().stream().filter(m -> "STORE_MANAGER".equals(m.role())).count();
        long engineerCount = dataset.members().stream().filter(m -> "ENGINEER".equals(m.role())).count();
        assertThat(hqCount).isEqualTo(2);
        assertThat(managerCount).isEqualTo(15);
        assertThat(engineerCount).isEqualTo(8);

        Set<String> emails = dataset.users().stream().map(SyntheticDataset.UserRow::email).collect(Collectors.toSet());
        assertThat(emails).contains("hq@repair-seed.example", "hq2@repair-seed.example",
                "store01@repair-seed.example", "store15@repair-seed.example",
                "eng01@repair-seed.example", "eng08@repair-seed.example");

        // 单店与多店管理覆盖
        Map<Long, Long> storesPerManager = dataset.memberStores().stream()
                .collect(Collectors.groupingBy(SyntheticDataset.MemberStoreRow::userId, Collectors.counting()));
        assertThat(storesPerManager.values()).anyMatch(c -> c == 1L);
        assertThat(storesPerManager.values()).anyMatch(c -> c >= 2L);

        // 设施数量：每店初始台账 20-50 台
        Map<Long, Long> initialAssetsPerStore = dataset.assets().stream()
                .filter(a -> a.sourcePurchaseItemId() == null)
                .collect(Collectors.groupingBy(SyntheticDataset.AssetRow::storeId, Collectors.counting()));
        assertThat(initialAssetsPerStore).hasSize(15);
        assertThat(initialAssetsPerStore.values()).allSatisfy(c -> assertThat(c).isBetween(20L, 50L));

        // 工单规模与窗口分布
        assertThat(dataset.tickets()).hasSize(720);
        long recent90 = dataset.tickets().stream()
                .filter(t -> !t.submittedAt().isBefore(dataset.referenceTime().minus(90, ChronoUnit.DAYS)))
                .count();
        assertThat(recent90).isBetween(180L, 220L);

        long recent30Active = dataset.tickets().stream()
                .filter(t -> !t.status().terminal())
                .filter(t -> !t.submittedAt().isBefore(dataset.referenceTime().minus(30, ChronoUnit.DAYS)))
                .count();
        assertThat(recent30Active).isGreaterThanOrEqualTo(20L);

        // 7 个非终态每个至少 2 张
        for (TicketStatus nonTerminal : EnumSet.of(
                TicketStatus.SUBMITTED, TicketStatus.WAITING_PROCUREMENT, TicketStatus.READY_FOR_DISPATCH,
                TicketStatus.ASSIGNED, TicketStatus.ACCEPTED, TicketStatus.IN_PROGRESS, TicketStatus.WAITING_ACCEPTANCE)) {
            long count = dataset.tickets().stream().filter(t -> t.status() == nonTerminal).count();
            assertThat(count).as("非终态 %s 数量", nonTerminal).isGreaterThanOrEqualTo(2L);
        }

        // 2. 不变量校验器全量 100% PASS
        SeedInvariantVerifier verifier = new SeedInvariantVerifier(policy);
        SeedInvariantVerifier.VerificationReport report = verifier.verifyInMemory(dataset);

        assertThat(report.allPassed())
                .as("不变量校验结果: %s", report.checks())
                .isTrue();
        assertThat(report.checks()).hasSize(6);
        assertThat(report.checks()).allMatch(SeedInvariantVerifier.CheckResult::passed);

        // 4 类 SLA 超时至少各 1 张
        assertThat(report.distributionStats().slaOverdueCounts().getOrDefault("REVIEW", 0)).isGreaterThanOrEqualTo(1);
        assertThat(report.distributionStats().slaOverdueCounts().getOrDefault("ACCEPT", 0)).isGreaterThanOrEqualTo(1);
        assertThat(report.distributionStats().slaOverdueCounts().getOrDefault("REPAIR", 0)).isGreaterThanOrEqualTo(1);
        assertThat(report.distributionStats().slaOverdueCounts().getOrDefault("ACCEPTANCE", 0)).isGreaterThanOrEqualTo(1);

        // 无噪声规则回放对照：UNDECIDED 单独报告，可判定一致率约 90%
        assertThat(report.replayStats().undecidedTickets()).isPositive();
        assertThat(report.replayStats().agreementRate()).isBetween(0.87, 0.93);

        // 夏季冷柜倍率显著偏高
        assertThat(report.distributionStats().freezerSummerMultiplierActual()).isGreaterThan(1.7);
    }

    @Test
    void zeroNoiseOverrideProduces100PercentRuleReplayAgreement() throws Exception {
        ReviewPolicy policy = ReviewPolicy.load(ReviewPolicy.defaultPolicyPath());
        SyntheticDataGenerator generator = new SyntheticDataGenerator(policy);
        SyntheticDataset zeroNoise = generator.generate(policy.defaultSeed(), 0.0, null, TEST_DEMO_PASSWORD);

        SeedInvariantVerifier verifier = new SeedInvariantVerifier(policy);
        SeedInvariantVerifier.VerificationReport report = verifier.verifyInMemory(zeroNoise);

        assertThat(report.allPassed()).as("0% 噪声校验结果: %s", report.checks()).isTrue();
        assertThat(report.replayStats().decidableTickets()).isPositive();
        assertThat(report.replayStats().undecidedTickets()).isPositive();
        assertThat(report.replayStats().agreementRate()).isEqualTo(1.0);
    }
}
