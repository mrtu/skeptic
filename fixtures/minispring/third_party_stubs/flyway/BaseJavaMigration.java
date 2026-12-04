package io.example.third_party.flyway;

public abstract class BaseJavaMigration {
    public abstract void migrate(Context context) throws Exception;
}
