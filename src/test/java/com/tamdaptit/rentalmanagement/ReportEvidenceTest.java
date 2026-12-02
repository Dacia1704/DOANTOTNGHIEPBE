package com.tamdaptit.rentalmanagement;

import com.tamdaptit.rentalmanagement.report.entity.ReportEvidence;
import com.tamdaptit.rentalmanagement.report.entity.Report;
import com.tamdaptit.rentalmanagement.report.mapper.ReportMapper;
import com.tamdaptit.rentalmanagement.report.dto.response.ReportEvidenceResponse;
import com.tamdaptit.rentalmanagement.report.repository.ReportEvidenceRepository;
import com.tamdaptit.rentalmanagement.report.repository.ReportRepository;
import com.tamdaptit.rentalmanagement.report.service.ReportEvidenceStorage;
import com.tamdaptit.rentalmanagement.report.service.ReportService;
import com.tamdaptit.rentalmanagement.report.service.impl.ReportEvidenceServiceImpl;
import com.tamdaptit.rentalmanagement.storage.service.ImageValidator;
import com.tamdaptit.rentalmanagement.storage.service.StorageFolder;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.util.Optional;

import static com.tamdaptit.rentalmanagement.TestErrors.assertError;
import static com.tamdaptit.rentalmanagement.common.exception.ErrorCode.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class ReportEvidenceTest {
    private final ReportService reports = mock(ReportService.class);
    private final ReportRepository reportRepository = mock(ReportRepository.class);
    private final ReportEvidenceRepository evidence = mock(ReportEvidenceRepository.class);
    private final ReportEvidenceStorage storage = mock(ReportEvidenceStorage.class);
    private final ImageValidator validator = mock(ImageValidator.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final ReportMapper mapper = mock(ReportMapper.class);
    private final ReportEvidenceServiceImpl service = new ReportEvidenceServiceImpl(
            reports, reportRepository, evidence, storage, validator, mapper, transactions);

    @Test
    void uploadRechecksAccessAfterLockAndReturnsUrlUsingPersistedEvidenceId() throws Exception {
        stubTransaction();
        byte[] image = {1, 2, 3};
        var file = new MockMultipartFile("image", "photo.jpg", "image/jpeg", image);
        var report = Report.builder().id("report").build();
        when(validator.validate(file)).thenReturn(image);
        when(reportRepository.lock("report")).thenReturn(Optional.of(report));
        when(evidence.saveAndFlush(any(ReportEvidence.class))).thenAnswer(call -> {
            ReportEvidence saved = call.getArgument(0);
            saved.setId("persisted");
            return saved;
        });
        when(mapper.toResponse(any(ReportEvidence.class))).thenAnswer(call -> {
            ReportEvidence saved = call.getArgument(0);
            return new ReportEvidenceResponse(saved.getId(), saved.getImageUrl(), saved.getCreatedAt());
        });

        var result = service.upload("viewer", "report", file);

        assertThat(result.contentUrl()).isEqualTo("/api/reports/report/evidences/persisted/content");
        var calls = inOrder(reports, storage, reportRepository, evidence);
        calls.verify(reports).checkUpload("viewer", "report");
        calls.verify(storage).upload(endsWith(".jpg"), same(image));
        calls.verify(reportRepository).lock("report");
        calls.verify(reports).checkUpload("viewer", "report");
        calls.verify(evidence).saveAndFlush(argThat(saved -> saved.getReport() == report));
        calls.verify(evidence).flush();
        verify(storage, never()).delete(anyString());
    }

    @Test
    void missingEvidenceAndStorageFailureReturnDifferentDomainErrors() throws Exception {
        stubTransaction();
        assertError(REPORT_EVIDENCE_NOT_FOUND, () -> service.download("viewer", "report", "photo"));
        var key = assetKey("report");
        when(evidence.findByIdAndReport_Id("photo", "report")).thenReturn(Optional.of(
                ReportEvidence.builder().imagePublicId(key).build()));
        when(storage.download(key)).thenThrow(new java.io.IOException("unavailable"));
        assertError(REPORT_EVIDENCE_UNAVAILABLE, () -> service.download("viewer", "report", "photo"));
    }

    @Test
    void downloadsOnlyEvidenceFromRequestedReport() throws Exception {
        stubTransaction();
        String key = assetKey("report");
        byte[] image = {1, 2, 3};
        when(evidence.findByIdAndReport_Id("photo", "report")).thenReturn(Optional.of(
                ReportEvidence.builder().imagePublicId(key).build()));
        when(storage.download(key)).thenReturn(image);

        var content = service.download("viewer", "report", "photo");

        assertThat(content.bytes()).containsExactly(image);
        assertThat(content.contentType()).isEqualTo("image/png");
        var calls = inOrder(reports, evidence, storage);
        calls.verify(reports).detail("viewer", "report");
        calls.verify(evidence).findByIdAndReport_Id("photo", "report");
        calls.verify(storage).download(key);
    }

    @Test
    void rejectsAssetKeyFromDifferentReportWithoutReadingStorage() {
        stubTransaction();
        when(evidence.findByIdAndReport_Id("photo", "report")).thenReturn(Optional.of(
                ReportEvidence.builder().imagePublicId(assetKey("other")).build()));

        assertError(REPORT_EVIDENCE_UNAVAILABLE, () -> service.download("viewer", "report", "photo"));

        verifyNoInteractions(storage);
    }

    @Test
    void deletesUploadedAssetIfReportDisappearsBeforeMetadataIsSaved() throws Exception {
        stubTransaction();
        byte[] image = {1, 2, 3};
        var file = new MockMultipartFile("image", "photo.png", "image/png", image);
        when(validator.validate(file)).thenReturn(image);

        assertError(REPORT_NOT_FOUND, () -> service.upload("viewer", "report", file));

        var key = ArgumentCaptor.forClass(String.class);
        var calls = inOrder(storage, reportRepository);
        calls.verify(storage).upload(key.capture(), same(image));
        calls.verify(reportRepository).lock("report");
        calls.verify(storage).delete(key.getValue());
        assertThat(key.getValue()).endsWith(".png");
        verifyNoInteractions(evidence);
    }

    private void stubTransaction() {
        when(transactions.getTransaction(any(TransactionDefinition.class))).thenReturn(new SimpleTransactionStatus());
    }

    private String assetKey(String reportId) {
        return "rental-management/" + StorageFolder.forReport(reportId) + "/photo.png";
    }
}
