CREATE TABLE IF NOT EXISTS accounts (
    email VARCHAR(120) PRIMARY KEY,
    display_name VARCHAR(80) NOT NULL,
    password_hash VARCHAR(100) NOT NULL,
    role VARCHAR(20) NOT NULL,
    building VARCHAR(100)
);
