CREATE TABLE IF NOT EXISTS technician_schedule (
    email VARCHAR(120) PRIMARY KEY
);
CREATE TABLE IF NOT EXISTS visits (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    technician_email VARCHAR(120) NOT NULL,
    technician_name VARCHAR(80) NOT NULL,
    building VARCHAR(100) NOT NULL,
    category VARCHAR(20) NOT NULL,
    starts_at DATETIME(6) NOT NULL,
    ends_at DATETIME(6) NOT NULL,
    callout_fee_paise INT NOT NULL,
    confirmed_at DATETIME(6),
    INDEX technician_visits (technician_email, starts_at, ends_at)
);
CREATE TABLE IF NOT EXISTS appointments (
    repair_id BIGINT PRIMARY KEY,
    visit_id BIGINT NOT NULL,
    resident_email VARCHAR(120) NOT NULL,
    resident_name VARCHAR(80) NOT NULL,
    unit_number VARCHAR(20) NOT NULL,
    description VARCHAR(500) NOT NULL,
    starts_at DATETIME(6) NOT NULL,
    ends_at DATETIME(6) NOT NULL,
    fee_share_paise INT NOT NULL,
    accepted_at DATETIME(6),
    INDEX resident_appointments (resident_email),
    FOREIGN KEY (visit_id) REFERENCES visits(id)
);
