package com.bx.implatform.migration;

import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MigrationVersionsTest {
    @Test
    void platformAndCommonShareOneFlywayVersionSequence() throws IOException {
        var resolver = new PathMatchingResourcePatternResolver();
        Map<MigrationVersion, String> scripts = new HashMap<>();
        for (Resource script : resolver.getResources("classpath*:db/migration/V*__*.sql")) {
            String name = script.getFilename();
            var version = MigrationVersion.fromVersion(name.substring(1, name.indexOf("__")));
            String previous = scripts.putIfAbsent(version, name);
            assertNull(previous, () -> "Duplicate Flyway version " + version + " in " + previous + " and " + name);
        }
        assertTrue(scripts.containsValue("V1__init.sql"), "common migrations missing");
        assertTrue(scripts.containsValue("V3__add_user_email.sql"), "platform migrations missing");
    }
}
