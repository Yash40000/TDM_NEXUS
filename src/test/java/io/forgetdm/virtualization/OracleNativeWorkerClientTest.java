package io.forgetdm.virtualization;

import io.forgetdm.common.ApiException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;
import java.nio.file.*;
import static org.junit.jupiter.api.Assertions.*;

class OracleNativeWorkerClientTest {
    @TempDir Path directory;
    @Test void defaultDisabledHasNoWorkers() {
        var client = new OracleNativeWorkerClient(new MockEnvironment());
        assertFalse(client.enabled()); assertTrue(client.workers().isEmpty()); assertThrows(ApiException.class, () -> client.worker("anything"));
        assertFalse(client.lifecycleEnabled());
    }
    @Test void lifecycleRequiresBothIndependentFlags() {
        assertFalse(new OracleNativeWorkerClient(new MockEnvironment().withProperty("scenara.oracle-native.enabled", "true")).lifecycleEnabled());
        assertFalse(new OracleNativeWorkerClient(new MockEnvironment().withProperty("scenara.oracle-native.lifecycle-enabled", "true")).lifecycleEnabled());
        assertTrue(new OracleNativeWorkerClient(new MockEnvironment().withProperty("scenara.oracle-native.enabled", "true")
                .withProperty("scenara.oracle-native.lifecycle-enabled", "true")).lifecycleEnabled());
    }
    @Test void transportPinsHostAndUsesOnlyFixedProgram() throws Exception {
        var ssh = Files.createFile(directory.resolve("ssh")); var key = Files.createFile(directory.resolve("key")); var hosts = Files.createFile(directory.resolve("hosts"));
        var client = new OracleNativeWorkerClient(new MockEnvironment().withProperty("scenara.oracle-native.ssh-binary", ssh.toString()));
        var command = client.command(new OracleNativeWorkerClient.Worker("lab", "Lab", 1L, "lab.example.test", "scenara", 22, key.toString(), hosts.toString(), null));
        assertTrue(command.contains("StrictHostKeyChecking=yes")); assertTrue(command.contains("BatchMode=yes")); assertTrue(command.contains("IdentitiesOnly=yes"));
        assertTrue(command.contains("none")); assertEquals("/usr/bin/python3 -I /opt/scenara/oracle-native/worker.py", command.get(command.size() - 1));
        assertFalse(command.toString().contains("StrictHostKeyChecking=no"));
    }
}
