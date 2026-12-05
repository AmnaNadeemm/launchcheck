package com.launchcheck.service;

import com.launchcheck.model.TestRun;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class ReportStore {

    private final ConcurrentHashMap<String, TestRun> store = new ConcurrentHashMap<>();

    public void save(TestRun testRun) {
        if (testRun != null && testRun.id() != null) {
            store.put(testRun.id(), testRun);
        }
    }

    public Optional<TestRun> findById(String id) {
        if (id == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(store.get(id));
    }

    public Collection<TestRun> findAll() {
        return store.values();
    }
}
