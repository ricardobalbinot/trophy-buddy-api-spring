package dev.trophybuddy.api.library;

import dev.trophybuddy.api.support.ApiFailure;
import java.util.List;
import java.util.Locale;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/profiles")
class PublicProfileController {

	private final LibraryRepository libraries;

	PublicProfileController(LibraryRepository libraries) {
		this.libraries = libraries;
	}

	@GetMapping("/{handle}")
	PublicProfile profile(@PathVariable String handle) {
		if (!handle.matches("[a-zA-Z][a-zA-Z0-9_-]{2,15}")) {
			throw missing();
		}
		var library = libraries.findPublished(handle.toLowerCase(Locale.ROOT));
		if (library == null) {
			throw missing();
		}
		var profile = library.profile();
		return new PublicProfile(profile.onlineId(), profile.avatarUrl(), profile.trophySummary(),
				library.games().stream().map(PublicGame::from).toList());
	}

	private static ApiFailure missing() {
		return new ApiFailure("public_profile_not_found", 404);
	}

	// The public response excludes account identifiers, activity timestamps and private
	// trophy details.
	record PublicProfile(String onlineId, String avatarUrl, LibrarySnapshot.Summary trophySummary,
			List<PublicGame> games) {
	}

	record PublicGame(String id, String title, String platform, String imageUrl, Integer earned, Integer total,
			Integer progress, boolean platinum) {
		static PublicGame from(LibrarySnapshot.Game game) {
			return new PublicGame(game.id(), game.title(), game.platform(), game.imageUrl(), game.earned(),
					game.total(), game.progress(), game.platinum());
		}
	}

}
