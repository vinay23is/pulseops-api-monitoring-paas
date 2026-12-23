package dev.pulseops.support;

import dev.pulseops.entity.Monitor;
import dev.pulseops.entity.Project;
import dev.pulseops.entity.User;
import dev.pulseops.repository.MonitorRepository;
import dev.pulseops.repository.ProjectRepository;
import dev.pulseops.repository.UserRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import redis.embedded.RedisServer;

import java.io.IOException;
import java.net.ServerSocket;
import java.util.UUID;

/**
 * Full application context against H2 and a real Redis process. Tests are deliberately not
 * transactional: a surrounding transaction would hide lazy-loading failures.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
public abstract class IntegrationTest {

    private static final int REDIS_PORT = startRedis();

    @Autowired protected MockMvc mvc;
    @Autowired protected UserRepository userRepository;
    @Autowired protected ProjectRepository projectRepository;
    @Autowired protected MonitorRepository monitorRepository;

    @DynamicPropertySource
    static void redisProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.url", () -> "redis://localhost:" + REDIS_PORT);
    }

    protected User newUser() {
        return userRepository.save(User.builder()
                .name("Test").email(UUID.randomUUID() + "@example.com").password("unused").build());
    }

    protected Project newProject(User user) {
        return projectRepository.save(Project.builder()
                .name("Project").slug("p-" + UUID.randomUUID()).user(user).build());
    }

    protected Monitor newMonitor(Project project, String url) {
        return monitorRepository.save(Monitor.builder().name("Monitor").url(url).project(project).build());
    }

    private static int startRedis() {
        try {
            int port;
            try (ServerSocket socket = new ServerSocket(0)) {
                port = socket.getLocalPort();
            }
            RedisServer server = new RedisServer(port);
            server.start();
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                try {
                    server.stop();
                } catch (IOException ignored) {
                    // JVM is exiting
                }
            }));
            return port;
        } catch (IOException e) {
            throw new IllegalStateException("Could not start embedded Redis", e);
        }
    }
}
