CREATE TABLE IF NOT EXISTS repair_requests (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    resident_email VARCHAR(120) NOT NULL,
    resident_name VARCHAR(80) NOT NULL,
    building VARCHAR(100) NOT NULL,
    unit_number VARCHAR(20) NOT NULL,
    category VARCHAR(20) NOT NULL,
    description VARCHAR(500) NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    INDEX resident_requests (resident_email, id)
);
