package rw.medhub.platform.invitation;

import java.util.List;
import java.util.UUID;

import rw.medhub.platform.tenant.TenantContext;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class InvitationDeliveryWorkerSchedulerTest {

    @AfterEach
    void clearTenantContext() {
        TenantContext.clear();
    }

    @Test
    void pollsTrustedTenantListDispatchesAndRunsExpiryCleanupInTenantContext() {
        InvitationWorkTenantEnumerator enumerator = mock(InvitationWorkTenantEnumerator.class);
        InvitationDeliveryDispatcher dispatcher = mock(InvitationDeliveryDispatcher.class);
        InvitationDeliveryOutbox outbox = mock(InvitationDeliveryOutbox.class);
        InvitationDeliveryOperationsService operations = mock(InvitationDeliveryOperationsService.class);
        UUID firstTenant = UUID.randomUUID();
        UUID secondTenant = UUID.randomUUID();

        when(enumerator.findTenantsWithWork(20)).thenReturn(List.of(firstTenant, secondTenant));
        when(dispatcher.dispatchTenantBatch(firstTenant, "worker-test", 15)).thenReturn(2);
        when(dispatcher.dispatchTenantBatch(secondTenant, "worker-test", 15)).thenReturn(1);
        doAnswer(invocation -> {
            assertEquals(firstTenant, TenantContext.getTenantId());
            return 0;
        }).when(outbox).cleanupExpired(firstTenant);
        doAnswer(invocation -> {
            assertEquals(secondTenant, TenantContext.getTenantId());
            return 0;
        }).when(outbox).cleanupExpired(secondTenant);

        InvitationDeliveryWorkerScheduler scheduler = new InvitationDeliveryWorkerScheduler(
                enumerator, dispatcher, outbox, operations, "worker-test", 20, 15);

        assertEquals(3, scheduler.pollOnce());
        verify(enumerator).findTenantsWithWork(20);
        verify(operations, times(2)).heartbeat("worker-test", true, null);
        verify(dispatcher).dispatchTenantBatch(firstTenant, "worker-test", 15);
        verify(dispatcher).dispatchTenantBatch(secondTenant, "worker-test", 15);
        verify(outbox).cleanupExpired(firstTenant);
        verify(outbox).cleanupExpired(secondTenant);
        assertNull(TenantContext.getTenantId());
    }

    @Test
    void oneTenantFailureDoesNotStopOtherTenantsAndContextIsCleared() {
        InvitationWorkTenantEnumerator enumerator = mock(InvitationWorkTenantEnumerator.class);
        InvitationDeliveryDispatcher dispatcher = mock(InvitationDeliveryDispatcher.class);
        InvitationDeliveryOutbox outbox = mock(InvitationDeliveryOutbox.class);
        InvitationDeliveryOperationsService operations = mock(InvitationDeliveryOperationsService.class);
        UUID failedTenant = UUID.randomUUID();
        UUID healthyTenant = UUID.randomUUID();

        when(enumerator.findTenantsWithWork(anyInt())).thenReturn(List.of(failedTenant, healthyTenant));
        doThrow(new IllegalStateException("sensitive provider response must not be logged"))
                .when(dispatcher).dispatchTenantBatch(failedTenant, "worker-test", 10);
        when(dispatcher.dispatchTenantBatch(healthyTenant, "worker-test", 10)).thenReturn(1);

        InvitationDeliveryWorkerScheduler scheduler = new InvitationDeliveryWorkerScheduler(
                enumerator, dispatcher, outbox, operations, "worker-test", 10, 10);

        assertEquals(1, scheduler.pollOnce());
        verify(outbox, never()).cleanupExpired(failedTenant);
        verify(outbox).cleanupExpired(healthyTenant);
        assertNull(TenantContext.getTenantId());
    }

    @Test
    void rejectsUnsafeBatchSettings() {
        assertThrows(IllegalArgumentException.class, () -> new InvitationDeliveryWorkerScheduler(
                mock(InvitationWorkTenantEnumerator.class),
                mock(InvitationDeliveryDispatcher.class),
                mock(InvitationDeliveryOutbox.class),
                mock(InvitationDeliveryOperationsService.class),
                "worker-test", 101, 10));
        assertThrows(IllegalArgumentException.class, () -> new InvitationDeliveryWorkerScheduler(
                mock(InvitationWorkTenantEnumerator.class),
                mock(InvitationDeliveryDispatcher.class),
                mock(InvitationDeliveryOutbox.class),
                mock(InvitationDeliveryOperationsService.class),
                "worker-test", 10, 0));
    }
}
