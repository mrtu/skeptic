package io.example.polymon.tests;

import io.example.third_party.junit.Test;
import io.example.third_party.junit.Before;
import io.example.polymon.model.ExperimentCompilable;

/**
 * Unit tests for ExperimentService.
 * Example of @Test methods for test reachability analysis.
 */
public class ExperimentServiceTest {

    private ExperimentService service;

    @Before
    public void setUp() {
        service = new ExperimentService();
    }

    @Test
    public void testCreateExperiment() {
        ExperimentCompilable exp = service.create("test-experiment");
        assert exp != null;
    }

    @Test
    public void testUpdateExperiment() {
        ExperimentCompilable exp = service.create("test");
        service.update(exp.getId(), "updated-name");
    }

    @Test
    public void testDeleteExperiment() {
        ExperimentCompilable exp = service.create("test");
        service.delete(exp.getId());
    }

    @Test(expected = IllegalArgumentException.class)
    public void testCreateWithNullName() {
        service.create(null);
    }

    // Stub service class for testing
    static class ExperimentService {
        public ExperimentCompilable create(String name) {
            if (name == null) {
                throw new IllegalArgumentException("Name cannot be null");
            }
            return new ExperimentCompilable(1L, name, "description");
        }

        public void update(long id, String name) {
            // Stub
        }

        public void delete(long id) {
            // Stub
        }
    }
}
