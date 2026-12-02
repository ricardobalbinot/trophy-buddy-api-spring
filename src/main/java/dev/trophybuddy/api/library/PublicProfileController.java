package dev.trophybuddy.api.library;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.node.ObjectNode;

@RestController
@RequestMapping("/api/v1/profiles")
class PublicProfileController {

	private final PublicProfileReader profiles;

	PublicProfileController(PublicProfileReader profiles) {
		this.profiles = profiles;
	}

	@GetMapping("/{profileId}")
	PublicProfileReader.Profile profile(@PathVariable String profileId) {
		return profiles.profile(profileId);
	}

	@GetMapping("/{profileId}/games/{gameId}")
	ObjectNode game(@PathVariable String profileId, @PathVariable String gameId) {
		return profiles.game(profileId, gameId, null);
	}

	@GetMapping("/{profileId}/games/{gameId}/trophies/{trophyId}")
	ObjectNode trophy(@PathVariable String profileId, @PathVariable String gameId, @PathVariable int trophyId) {
		return profiles.game(profileId, gameId, trophyId);
	}

}
