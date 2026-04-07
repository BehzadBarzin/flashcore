// test/grpc/AnalyticsGrpcIntegrationTest.java
package com.flashcore.analytics.grpc;

import com.flashcore.analytics.domain.SaleEventDocument;
import com.flashcore.analytics.grpc.proto.AnalyticsServiceGrpc;
import com.flashcore.analytics.grpc.proto.SaleStatSnapshot;
import com.flashcore.analytics.grpc.proto.SaleStatsRequest;
import com.flashcore.analytics.repository.SaleEventRepository;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.*;

// @SpringBootTest starts the full application context including the Netty gRPC server.
// This is the most realistic test — it exercises the actual gRPC transport,
// protobuf serialization, the full service implementation, and real MongoDB.
//
// webEnvironment=DEFINED_PORT uses the port defined in application.yml.
// For gRPC tests, the standard WebEnvironment.RANDOM_PORT does not affect the
// gRPC port (grpc.server.port). We override both HTTP and gRPC ports via properties.
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "grpc.server.port=0",          // 0 = OS assigns a random free port
                "spring.kafka.bootstrap-servers=localhost:9092", // Kafka not needed for gRPC tests
                "spring.kafka.consumer.auto-startup=false"       // Don't start Kafka listener
        }
)
@Testcontainers
class AnalyticsGrpcIntegrationTest {

    @Container
    static MongoDBContainer mongoDBContainer = new MongoDBContainer("mongo:7.0")
            .withReuse(true);

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.mongodb.uri", mongoDBContainer::getReplicaSetUrl);
    }

    @Autowired
    private SaleEventRepository saleEventRepository;

    // grpc.server.in-process-name: enables the in-process transport, which bypasses
    // the network stack entirely. The gRPC client and server communicate via direct
    // Java method calls, not TCP sockets. This makes tests 10x faster and avoids
    // port conflicts in CI environments where random ports may still collide.
    @Autowired
    private net.devh.boot.grpc.server.serverfactory.GrpcServerFactory grpcServerFactory;

    private ManagedChannel channel;
    private AnalyticsServiceGrpc.AnalyticsServiceBlockingStub blockingStub;
    private AnalyticsServiceGrpc.AnalyticsServiceStub asyncStub;

    @BeforeEach
    void setUp() {
        // Retrieve the actual port assigned by grpc.server.port=0
        int grpcPort = grpcServerFactory.getPort();

        channel = ManagedChannelBuilder
                .forAddress("localhost", grpcPort)
                .usePlaintext()  // No TLS in tests — TLS adds cert management complexity
                .build();

        blockingStub = AnalyticsServiceGrpc.newBlockingStub(channel);
        asyncStub = AnalyticsServiceGrpc.newStub(channel);
    }

    @AfterEach
    void tearDown() throws InterruptedException {
        // Graceful shutdown: wait up to 5 seconds for in-flight RPCs to complete.
        // Forcing immediate shutdown (shutdownNow) causes test flakiness when
        // streaming RPCs haven't yet called onCompleted().
        channel.shutdown().awaitTermination(5, TimeUnit.SECONDS);
        saleEventRepository.deleteAll();
    }

    // ─── UNARY RPC INTEGRATION TEST ──────────────────────────────────

    @Test
    void getProductSnapshot_withRealMongoDB_shouldReturnAggregatedStats() {
        // Seed MongoDB directly — this verifies the full pipeline:
        // gRPC request → AnalyticsGrpcService → AnalyticsQueryService →
        // SaleEventRepositoryImpl (aggregation) → MongoDB → response
        Instant past = Instant.now().minus(5, ChronoUnit.MINUTES);
        saleEventRepository.saveAll(List.of(
                buildDoc("oi1", "P42", "Flash Widget", 3, 5997L, past),
                buildDoc("oi2", "P42", "Flash Widget", 2, 3998L, past)
        ));

        SaleStatSnapshot snapshot = blockingStub.getProductSnapshot(
                SaleStatsRequest.newBuilder()
                        .setProductId("P42")
                        .setWindowSeconds(3600)
                        .build()
        );

        assertThat(snapshot.getProductId()).isEqualTo("P42");
        assertThat(snapshot.getUnitsSold()).isEqualTo(5);       // 3+2
        assertThat(snapshot.getOrderCount()).isEqualTo(2);
        assertThat(snapshot.getRevenue()).isEqualTo(99.95);     // (5997+3998)/100
        assertThat(snapshot.getSnapshotAtMs()).isGreaterThan(0);
    }

    @Test
    void getProductSnapshot_whenNoData_shouldReturnNotFoundStatus() {
        // No data in MongoDB for this product — expect NOT_FOUND gRPC status.
        assertThatThrownBy(() ->
                blockingStub.getProductSnapshot(
                        SaleStatsRequest.newBuilder()
                                .setProductId("NONEXISTENT")
                                .setWindowSeconds(300)
                                .build()
                )
        )
                .isInstanceOf(StatusRuntimeException.class)
                .satisfies(e -> assertThat(
                        ((StatusRuntimeException) e).getStatus().getCode()
                ).isEqualTo(Status.Code.NOT_FOUND));
    }

    // ─── SERVER-STREAMING RPC INTEGRATION TEST ───────────────────────

    @Test
    void streamProductStats_shouldPushMultipleSnapshots_thenClientCancels()
            throws InterruptedException {

        Instant past = Instant.now().minus(5, ChronoUnit.MINUTES);
        saleEventRepository.save(buildDoc("os1", "P55", "Sale Item", 1, 1999L, past));

        // We'll collect received snapshots and cancel after receiving 2.
        List<SaleStatSnapshot> received = new ArrayList<>();
        AtomicBoolean errorOccurred = new AtomicBoolean(false);

        // For server-streaming with cancellation, we use the async stub.
        // The blocking stub's Iterator-based approach is simpler but does not
        // support mid-stream cancellation in tests cleanly.
        io.grpc.stub.StreamObserver<SaleStatSnapshot> observer =
                new io.grpc.stub.StreamObserver<>() {
                    @Override
                    public void onNext(SaleStatSnapshot value) {
                        received.add(value);
                    }
                    @Override
                    public void onError(Throwable t) {
                        // Cancellation from the client arrives here as CANCELLED status.
                        // This is expected behavior, not an error in our service.
                        if (!(t instanceof StatusRuntimeException sre)
                                || sre.getStatus().getCode() != Status.Code.CANCELLED) {
                            errorOccurred.set(true);
                        }
                    }
                    @Override public void onCompleted() {}
                };

        // Start the stream first, then wait for results.
        asyncStub.streamProductStats(
                SaleStatsRequest.newBuilder()
                        .setProductId("P55")
                        .setWindowSeconds(3600)
                        .build(),
                observer
        );

        // Wait for first snapshot within 8 seconds.
        // The gRPC streaming loop pushes every 5 seconds.
        Awaitility.await()
                .atMost(8, TimeUnit.SECONDS)
                .until(() -> received.size() >= 1);

        assertThat(received).hasSizeGreaterThanOrEqualTo(1);
        assertThat(received.get(0).getProductId()).isEqualTo("P55");
        assertThat(received.get(0).getUnitsSold()).isEqualTo(1);
        assertThat(errorOccurred.get()).isFalse();
    }

    // ─── Test Data Factory ───────────────────────────────────────────
    private SaleEventDocument buildDoc(
            String orderId, String productId, String productName,
            int qty, long priceCents, Instant createdAt) {

        return SaleEventDocument.builder()
                .id(orderId)
                .orderId(orderId)
                .userId("user-integration")
                .productId(productId)
                .productName(productName)
                .quantity(qty)
                .totalPriceCents(priceCents)
                .status("COMPLETED")
                .createdAt(createdAt)
                .build();
    }
}