package com.promanage.github;

import com.promanage.user.EmployeeEntity;
import com.promanage.user.EmployeeRepository;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Resolves the project employee behind a GitHub login. The login is matched case-insensitively
 * against {@code employees.github_username}; no match means the event is shown with the login.
 */
@Service
public class GithubActivityService {

    public record Actor(UUID employeeId, String displayName) {}

    private final EmployeeRepository employeeRepository;
    private final GithubActivityRepository activityRepository;

    public GithubActivityService(
        EmployeeRepository employeeRepository,
        GithubActivityRepository activityRepository
    ) {
        this.employeeRepository = employeeRepository;
        this.activityRepository = activityRepository;
    }

    public Optional<Actor> resolveActor(UUID projectId, String githubLogin) {
        if (githubLogin == null || githubLogin.isBlank()) {
            return Optional.empty();
        }
        return employeeRepository.findByProjectIdAndGithubUsernameIgnoreCase(projectId, githubLogin)
            .map(employee -> new Actor(employee.getId(), displayName(employee)));
    }

    public void store(GithubActivityEventDocument document) {
        activityRepository.insertIfAbsent(document);
    }

    public static String displayName(EmployeeEntity employee) {
        return employee.getFullName();
    }
}
