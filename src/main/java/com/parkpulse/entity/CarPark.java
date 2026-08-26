package com.parkpulse.entity;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "car_park")
public class CarPark {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "car_park_no", nullable = false, unique = true, length = 20)
    private String carParkNo;

    @Column(name = "address", length = 255)
    private String address;

    @Column(name = "latitude", nullable = false)
    private Double latitude;

    @Column(name = "longitude", nullable = false)
    private Double longitude;

    @Column(name = "car_park_type", length = 100)
    private String carParkType;

    @Column(name = "parking_system", length = 100)
    private String parkingSystem;

    @Column(name = "short_term_parking", length = 50)
    private String shortTermParking;

    @Column(name = "free_parking", length = 100)
    private String freeParking;

    @Column(name = "night_parking", length = 10)
    private String nightParking;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @OneToOne(mappedBy = "carPark", cascade = CascadeType.ALL, fetch = FetchType.LAZY)
    private CarParkAvailability availability;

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
    public String getCarParkNo() { return carParkNo; }
    public void setCarParkNo(String carParkNo) { this.carParkNo = carParkNo; }
    public String getAddress() { return address; }
    public void setAddress(String address) { this.address = address; }
    public Double getLatitude() { return latitude; }
    public void setLatitude(Double latitude) { this.latitude = latitude; }
    public Double getLongitude() { return longitude; }
    public void setLongitude(Double longitude) { this.longitude = longitude; }
    public String getCarParkType() { return carParkType; }
    public void setCarParkType(String carParkType) { this.carParkType = carParkType; }
    public String getParkingSystem() { return parkingSystem; }
    public void setParkingSystem(String parkingSystem) { this.parkingSystem = parkingSystem; }
    public String getShortTermParking() { return shortTermParking; }
    public void setShortTermParking(String shortTermParking) { this.shortTermParking = shortTermParking; }
    public String getFreeParking() { return freeParking; }
    public void setFreeParking(String freeParking) { this.freeParking = freeParking; }
    public String getNightParking() { return nightParking; }
    public void setNightParking(String nightParking) { this.nightParking = nightParking; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public CarParkAvailability getAvailability() { return availability; }
    public void setAvailability(CarParkAvailability availability) { this.availability = availability; }
}
