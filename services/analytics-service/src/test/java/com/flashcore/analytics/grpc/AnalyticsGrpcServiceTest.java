// test/grpc/AnalyticsGrpcServiceTest.java
package com.flashcore.analytics.grpc;

import com.flashcore.analytics.dto.SaleStatDto;
import com.flashcore.analytics.grpc.proto.SaleStatSnapshot;
import com.flashcore.analytics.grpc.proto.SaleStatsRequest;
import com.flashcore.analytics.service.AnalyticsQueryService;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AnalyticsGrpcServiceTest {

    @Mock
    private AnalyticsQueryService analyticsQueryService;

    private AnalyticsGrpcService grpcService;

    @BeforeEach
    void setUp() {
        grpcService = new AnalyticsGrpcService(analyticsQueryService);
    }

    // ─── UNARY RPC TESTS ───────────────────────────────────────────

    @Test
    void getProductSnapshot_whenProductExists_shouldCallOnNextAndOnCompleted() {
        SaleStatDto mockStats = SaleStatDto.builder()
                .productId("P42")
                .productName("Flash Widget")
                .unitsSold(150)
                .revenue(2998.50)
                .orderCount(150)
                .snapshotAt(Instant.now())
                .build();

        when(analyticsQueryService.getProductStats("P42", 300L))
                .thenReturn(Optional.of(mockStats));

        // We capture calls to the StreamObserver using a custom test double.
        // We can't use Mockito.mock(StreamObserver.class) directly because
        // the assertions would be on the mock, not the actual message content.
        List<SaleStatSnapshot> received = new ArrayList<>();
        AtomicReference<Throwable> errorRef = new AtomicReference<>();
        boolean[] completedRef = {false};

        StreamObserver<SaleStatSnapshot> observer = new StreamObserver<>() {
            @Override public void onNext(SaleStatSnapshot value) { received.add(value); }
            @Override public void onError(Throwable t) { errorRef.set(t); }
            @Override public void onCompleted() { completedRef[0] = true; }
        };

        SaleStatsRequest request = SaleStatsRequest.newBuilder()
                .setProductId("P42")
                .setWindowSeconds(300)
                .build();

        grpcService.getProductSnapshot(request, observer);

        assertThat(received).hasSize(1);
        assertThat(received.get(0).getProductId()).isEqualTo("P42");
        assertThat(received.get(0).getUnitsSold()).isEqualTo(150);
        assertThat(received.get(0).getRevenue()).isEqualTo(2998.50);
        assertThat(completedRef[0]).isTrue();
        assertThat(errorRef.get()).isNull();
    }

    @Test
    void getProductSnapshot_whenProductNotFound_shouldCallOnErrorWithNotFound() {
        when(analyticsQueryService.getProductStats("UNKNOWN", 300L))
                .thenReturn(Optional.empty());

        AtomicReference<Throwable> errorRef = new AtomicReference<>();
        StreamObserver<SaleStatSnapshot> observer = new StreamObserver<>() {
            @Override public void onNext(SaleStatSnapshot value) {}
            @Override public void onError(Throwable t) { errorRef.set(t); }
            @Override public void onCompleted() {}
        };

        grpcService.getProductSnapshot(
                SaleStatsRequest.newBuilder()
                        .setProductId("UNKNOWN")
                        .setWindowSeconds(300)
                        .build(),
                observer
        );

        assertThat(errorRef.get()).isInstanceOf(StatusRuntimeException.class);
        StatusRuntimeException ex = (StatusRuntimeException) errorRef.get();
        // Assert the gRPC status code is NOT_FOUND, not INTERNAL.
        // Status code correctness matters: clients switch on status code
        // to decide whether to retry (UNAVAILABLE → retry) or not (NOT_FOUND → no retry).
        assertThat(ex.getStatus().getCode()).isEqualTo(Status.Code.NOT_FOUND);
    }

    @Test
    void getProductSnapshot_whenProductIdBlank_shouldCallOnErrorWithInvalidArgument() {
        AtomicReference<Throwable> errorRef = new AtomicReference<>();
        StreamObserver<SaleStatSnapshot> observer = new StreamObserver<>() {
            @Override public void onNext(SaleStatSnapshot value) {}
            @Override public void onError(Throwable t) { errorRef.set(t); }
            @Override public void onCompleted() {}
        };

        grpcService.getProductSnapshot(
                SaleStatsRequest.newBuilder().setProductId("").setWindowSeconds(300).build(),
                observer
        );

        // Blank productId should be rejected before any service call.
        verify(analyticsQueryService, never()).getProductStats(any(), anyLong());

        assertThat(errorRef.get()).isInstanceOf(StatusRuntimeException.class);
        assertThat(((StatusRuntimeException) errorRef.get()).getStatus().getCode())
                .isEqualTo(Status.Code.INVALID_ARGUMENT);
    }
}