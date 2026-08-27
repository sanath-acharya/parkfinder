package com.parkpulse.entity;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "car_park_availability")
public class CarParkAvailability {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @OneToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "car_park_id", nullable = false, unique = true)
    private CarPark carPark;

    @Column(name = "lots_available", nullable = false)
    private int lotsAvailable;

    @Column(name = "total_lots", nullable = false)
    private int totalLots;

    @Column(name = "lot_type", length = 10)
    private String lotType;

    @Column(name = "observed_at", nullable = false)
    private Instant observedAt;

    @Column(name = "last_successful_sync_at", nullable = false)
    private Instant lastSuccessfulSyncAt;

    @Column(name = "is_stale", nullable = false)
    private boolean stale;

    /**
     * Optimistic locking token. Protects against lost updates when two
     * synchronisation operations race to update the same car park's availability
     * (see V2 migration for the full rationale). Hibernate increments this
     * automatically on every UPDATE and includes it in the WHERE clause.
     */
    @Version
    @Column(name = "version", nullable = false)
    private long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    void onPersist() {
        createdAt = Instant.now();
        updatedAt = Instant.now();
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }

    public Long getId() { return id; }
    public CarPark getCarPark() { return carPark; }
    public void setCarPark(CarPark carPark) { this.carPark = carPark; }
    public int getLotsAvailable() { return lotsAvailable; }
    public void setLotsAvailable(int lotsAvailable) { this.lotsAvailable = lotsAvailable; }
    public int getTotalLots() { return totalLots; }
    public void setTotalLots(int totalLots) { this.totalLots = totalLots; }
    public String getLotType() { return lotType; }
    public void setLotType(String lotType) { this.lotType = lotType; }
    public Instant getObservedAt() { return observedAt; }
    public void setObservedAt(Instant observedAt) { this.observedAt = observedAt; }
    public Instant getLastSuccessfulSyncAt() { return lastSuccessfulSyncAt; }
    public void setLastSuccessfulSyncAt(Instant lastSuccessfulSyncAt) { this.lastSuccessfulSyncAt = lastSuccessfulSyncAt; }
    public boolean isStale() { return stale; }
    public void setStale(boolean stale) { this.stale = stale; }
    public long getVersion() { return version; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
