package dev.trophybuddy.api.account;

import dev.trophybuddy.api.support.ApiFailure;
import java.security.Principal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/account")
class AccountController {

	private final PsnConnections connections;

	AccountController(PsnConnections connections) {
		this.connections = connections;
	}

	@GetMapping
	PsnConnections.Account account(Principal principal) {
		return connections.account(principal.getName());
	}

	@PostMapping("/display-name")
	PsnConnections.Account rename(Principal principal, @RequestBody DisplayName body) {
		String name = body.displayName() == null ? "" : body.displayName().strip();
		if (name.isBlank() || name.length() > 100 || name.codePoints().anyMatch(Character::isISOControl)) {
			throw new ApiFailure("invalid_display_name", 422);
		}
		return connections.rename(principal.getName(), name);
	}

	// Keep the previous path available while existing frontend sessions roll forward.
	@PostMapping({ "/psn/code", "/psn/challenge" })
	PsnConnections.Account generateCode(Principal principal, @RequestBody OnlineId body) {
		String id = body.onlineId() == null ? "" : body.onlineId().strip();
		if (!id.matches("[a-zA-Z][a-zA-Z0-9_-]{2,15}")) {
			throw new ApiFailure("invalid_online_id", 422);
		}
		return connections.start(principal.getName(), id);
	}

	@PostMapping("/psn/verify")
	PsnConnections.Account verify(Principal principal) {
		return connections.verify(principal.getName());
	}

	@PostMapping("/psn/unlink")
	PsnConnections.Account unlink(Principal principal) {
		return connections.unlink(principal.getName());
	}

	/**
	 * Keep older clients working during rollout; visibility now follows the verified
	 * connection.
	 */
	@Deprecated
	@PostMapping("/psn/public-profile")
	PsnConnections.Account legacyPublicProfile(Principal principal, @RequestBody PublicProfile body) {
		if (body.published() == null) {
			throw new ApiFailure("invalid_request", 422);
		}
		connections.requireLink(principal.getName());
		return connections.account(principal.getName());
	}

	record PublicProfile(Boolean published) {
	}

	@PostMapping("/psn/profile-settings")
	PsnConnections.Account customize(Principal principal, @RequestBody PsnConnections.Appearance body) {
		return connections.customize(principal.getName(), body);
	}

	record DisplayName(String displayName) {
	}

	record OnlineId(String onlineId) {
	}

}
