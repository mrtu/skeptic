package io.example.third_party.flyway;

import java.sql.Connection;

public interface Context {
    Connection getConnection();
}
