package com.etheric.service;

import com.etheric.model.MembershipAssignmentView;
import com.etheric.repository.ClientRepository;
import com.etheric.repository.UserClientMembershipRepository;
import com.etheric.repository.UserRepository;
import io.smallrye.mutiny.Uni;
import jakarta.enterprise.context.ApplicationScoped;
import lombok.RequiredArgsConstructor;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@ApplicationScoped
@RequiredArgsConstructor
public class UserClientMembershipService {

    private final UserClientMembershipRepository membershipRepository;
    private final ClientRepository clientRepository;
    private final UserRepository userRepository;

    public Uni<Boolean> isMember(String userId, String clientId) {
        if (userId == null || userId.isBlank()) {
            return Uni.createFrom().item(false);
        }
        try {
            return membershipRepository.isMember(UUID.fromString(userId), clientId);
        } catch (IllegalArgumentException e) {
            return Uni.createFrom().item(false);
        }
    }

    /**
     * Whether the user may complete OAuth for this client. The user must exist and be enabled;
     * then {@code require_membership} decides: when false, any enabled user is allowed.
     * <p>
     * Called on every authorize, consent and token request, so a disabled account or a revoked
     * membership takes effect immediately, including for live sessions and refresh tokens.
     */
    public Uni<Boolean> canAuthenticate(String userId, String clientId) {
        if (userId == null || userId.isBlank() || clientId == null || clientId.isBlank()) {
            return Uni.createFrom().item(false);
        }
        UUID userUuid;
        try {
            userUuid = UUID.fromString(userId);
        } catch (IllegalArgumentException e) {
            return Uni.createFrom().item(false);
        }
        return userRepository.findUserById(userUuid).flatMap(userOpt -> {
            if (userOpt.isEmpty() || !userOpt.get().enabled) {
                return Uni.createFrom().item(false);
            }
            return clientRepository.findByClientId(clientId).flatMap(opt -> {
                if (opt.isEmpty()) {
                    return Uni.createFrom().item(false);
                }
                if (!opt.get().requireMembership) {
                    return Uni.createFrom().item(true);
                }
                return isMember(userId, clientId);
            });
        });
    }

    public Uni<List<MembershipAssignmentView>> listClientsForUser(UUID userId) {
        return membershipRepository.findClientIdsForUser(userId)
                .flatMap(assignedIds -> {
                    Set<String> assigned = new HashSet<>(assignedIds);
                    return clientRepository.findAllClients()
                            .map(clients -> clients.stream()
                                    .map(client -> new MembershipAssignmentView(
                                            client.clientId,
                                            client.clientName + " (" + client.clientId + ")",
                                            assigned.contains(client.clientId)))
                                    .toList());
                });
    }

    public Uni<List<MembershipAssignmentView>> listUsersForClient(String clientId) {
        return membershipRepository.findUserIdsForClient(clientId)
                .flatMap(assignedIds -> {
                    Set<UUID> assigned = new HashSet<>(assignedIds);
                    return userRepository.findAllUsers()
                            .map(users -> users.stream()
                                    .map(user -> new MembershipAssignmentView(
                                            user.id.toString(),
                                            user.username + (user.email != null ? " (" + user.email + ")" : ""),
                                            assigned.contains(user.id)))
                                    .toList());
                });
    }

    public Uni<AdminServiceResult<Void>> replaceUserClients(UUID userId, List<String> clientIds) {
        List<String> normalized = normalizeClientIds(clientIds);
        return validateAllClientsExist(normalized).flatMap(error -> {
            if (error != null) {
                return Uni.createFrom().item(AdminServiceResult.badRequest("invalid_request", error));
            }
            return membershipRepository.replaceUserClients(userId, normalized)
                    .replaceWith(AdminServiceResult.ok(null));
        });
    }

    public Uni<AdminServiceResult<Void>> replaceClientUsers(String clientId, List<UUID> userIds) {
        return clientRepository.findByClientId(clientId).flatMap(opt -> {
            if (opt.isEmpty()) {
                return Uni.createFrom().item(AdminServiceResult.notFound("not_found", "Client not found"));
            }
            List<UUID> normalized = userIds == null ? List.of() : userIds.stream().distinct().toList();
            return membershipRepository.replaceClientUsers(clientId, normalized)
                    .replaceWith(AdminServiceResult.ok(null));
        });
    }

    public Uni<Void> ensureMembership(UUID userId, String clientId) {
        return membershipRepository.ensureMembership(userId, clientId);
    }

    private static List<String> normalizeClientIds(List<String> clientIds) {
        List<String> normalized = new ArrayList<>();
        if (clientIds == null) {
            return normalized;
        }
        for (String clientId : clientIds) {
            if (clientId != null && !clientId.isBlank()) {
                normalized.add(clientId.trim());
            }
        }
        return normalized.stream().distinct().toList();
    }

    private Uni<String> validateAllClientsExist(List<String> clientIds) {
        if (clientIds.isEmpty()) {
            return Uni.createFrom().nullItem();
        }
        return validateClientAt(clientIds, 0);
    }

    private Uni<String> validateClientAt(List<String> clientIds, int index) {
        if (index >= clientIds.size()) {
            return Uni.createFrom().nullItem();
        }
        String clientId = clientIds.get(index);
        return clientRepository.findByClientId(clientId).flatMap(opt -> {
            if (opt.isEmpty()) {
                return Uni.createFrom().item("Unknown client_id: " + clientId);
            }
            return validateClientAt(clientIds, index + 1);
        });
    }
}
