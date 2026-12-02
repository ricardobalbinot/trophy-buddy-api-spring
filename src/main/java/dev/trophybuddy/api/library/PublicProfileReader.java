package dev.trophybuddy.api.library;

import dev.trophybuddy.api.psn.PsnClient;
import dev.trophybuddy.api.support.ApiFailure;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Build anonymous responses from one database snapshot so a renamed or reassigned address
 * cannot mix the presentation and library of different verified players.
 */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
class PublicProfileReader {

	private final JdbcClient jdbc;

	private final LibraryRepository libraries;

	private final DetailStore details;

	private final ObjectMapper json;

	PublicProfileReader(JdbcClient jdbc, LibraryRepository libraries, DetailStore details, ObjectMapper json) {
		this.jdbc = jdbc;
		this.libraries = libraries;
		this.details = details;
		this.json = json;
	}

	record Owner(String uid, String accountId, String fullName, String avatarUrl, String bannerUrl, String onlineId,
			String psnAvatar) {
	}

	record PublicGame(String id, String title, String platform, String imageUrl, Integer earned, Integer total,
			Integer progress, boolean platinum) {
		static PublicGame from(LibrarySnapshot.Game game) {
			return new PublicGame(game.id(), game.title(), game.platform(), game.imageUrl(), game.earned(),
					game.total(), game.progress(), game.platinum());
		}
	}

	record Highlight(PublicGame game, int trophyId, String name, String imageUrl, String type, String earnedAt,
			Double earnedRate) {
	}

	record Profile(boolean libraryReady, String onlineId, String fullName, String avatarUrl, String bannerUrl,
			LibrarySnapshot.Summary trophySummary, List<PublicGame> games, List<Highlight> platinums,
			List<Highlight> rarestTrophies) {
	}

	Profile profile(String profileId) {
		Owner owner = owner(profileId);
		var library = libraries.findPublicLibrary(profileId.toLowerCase(Locale.ROOT));
		if (library == null) {
			String avatar = owner.avatarUrl() == null || owner.avatarUrl().isBlank() ? owner.psnAvatar()
					: owner.avatarUrl();
			return new Profile(false, owner.onlineId(), owner.fullName(), avatar, owner.bannerUrl(), null, List.of(),
					List.of(), List.of());
		}
		var identity = library.profile();
		String avatar = owner.avatarUrl() == null || owner.avatarUrl().isBlank() ? identity.avatarUrl()
				: owner.avatarUrl();
		var highlights = highlights(owner, library);
		var platinums = highlights.stream()
			.filter(trophy -> trophy.type().equals("platinum"))
			.sorted(Comparator.comparing(
					(Highlight trophy) -> trophy.earnedAt() == null ? null : Instant.parse(trophy.earnedAt()),
					Comparator.nullsLast(Comparator.reverseOrder())))
			.limit(5)
			.toList();
		var rarest = highlights.stream()
			.filter(trophy -> trophy.earnedRate() != null)
			.sorted(Comparator.comparing(Highlight::earnedRate).thenComparing(Highlight::trophyId))
			.limit(5)
			.toList();
		return new Profile(true, identity.onlineId(), owner.fullName(), avatar, owner.bannerUrl(),
				identity.trophySummary(), library.games().stream().map(PublicGame::from).toList(), platinums, rarest);
	}

	/**
	 * Public reads use persisted observations only; visitors never spend the PSN query
	 * budget.
	 */
	ObjectNode game(String profileId, String gameId, Integer revealedTrophy) {
		Owner owner = owner(profileId);
		var library = libraries.findPublicLibrary(profileId.toLowerCase(Locale.ROOT));
		if (library == null) {
			throw missing();
		}
		var game = library.games()
			.stream()
			.filter(entry -> entry.id().equals(gameId))
			.findFirst()
			.orElseThrow(PublicProfileReader::missing);
		var cached = details.find(owner.uid(), gameId);
		if (cached != null && (!owner.accountId().equals(cached.path("profile").path("accountId").asText())
				|| !matchesCurrentGame(cached, game))) {
			cached = null;
		}
		var result = json.createObjectNode();
		result.set("game", json.valueToTree(PublicGame.from(game)));
		result.put("trophyStatus", cached == null ? "unavailable" : "available");
		result.set("groups", cached == null ? json.createArrayNode() : cached.path("groups"));
		var trophies = json.createArrayNode();
		if (cached != null) {
			for (var trophy : cached.path("trophies")) {
				if (revealedTrophy != null && trophy.path("id").asInt() != revealedTrophy) {
					continue;
				}
				ObjectNode safe = json.createObjectNode();
				for (String field : List.of("id", "groupId", "name", "description", "imageUrl", "type", "hidden",
						"earned", "earnedAt", "earnedRate")) {
					safe.set(field, trophy.path(field));
				}
				if (revealedTrophy == null && trophy.path("hidden").asBoolean() && !trophy.path("earned").asBoolean()) {
					safe.putNull("name").putNull("description").putNull("imageUrl");
				}
				trophies.add(safe);
			}
		}
		if (revealedTrophy != null) {
			if (trophies.isEmpty()) {
				throw missing();
			}
			return (ObjectNode) trophies.get(0);
		}
		result.set("trophies", trophies);
		return result;
	}

	/**
	 * A stored detail snapshot must describe the edition currently present in the public
	 * library.
	 */
	private static boolean matchesCurrentGame(ObjectNode cached, LibrarySnapshot.Game game) {
		var identity = cached.path("game");
		String service = identity.path("trophyService").asText(null);
		if (service == null) {
			service = List.of(identity.path("platform").asText().split(",")).contains("PS5") ? "trophy2" : "trophy";
		}
		return Objects.equals(game.trophySetId(), identity.path("trophySetId").asText())
				&& PsnClient.service(game).equals(service);
	}

	private Owner owner(String profileId) {
		if (!profileId.matches("[a-zA-Z][a-zA-Z0-9_-]{2,31}")) {
			throw missing();
		}
		return jdbc.sql("""
				SELECT c.uid, c.account_id, c.public_full_name, c.avatar_override, c.banner_override,
				       coalesce(p.online_id, c.online_id), p.avatar_url
				FROM psn_connections c LEFT JOIN psn_profiles p ON p.account_id = c.account_id
				WHERE c.public_slug = :slug
				""")
			.param("slug", profileId.toLowerCase(Locale.ROOT))
			.query((row, index) -> new Owner(row.getString(1), row.getString(2), row.getString(3), row.getString(4),
					row.getString(5), row.getString(6), row.getString(7)))
			.optional()
			.orElseThrow(PublicProfileReader::missing);
	}

	private List<Highlight> highlights(Owner owner, LibrarySnapshot library) {
		var games = library.games()
			.stream()
			.collect(java.util.stream.Collectors.toMap(LibrarySnapshot.Game::id,
					java.util.function.Function.identity()));
		return jdbc
			.sql("""
					WITH ranked AS (
					  SELECT p.game_id, t.trophy_id, t.name, t.image_url, t.type, p.earned_at,
					         coalesce(t.global_earned_rate, p.earned_rate) AS earned_rate,
					         row_number() OVER (PARTITION BY t.type ORDER BY p.earned_at::timestamptz DESC NULLS LAST, p.game_id, t.trophy_id) AS grade_rank,
					         row_number() OVER (ORDER BY coalesce(t.global_earned_rate, p.earned_rate) ASC NULLS LAST, p.game_id, t.trophy_id) AS rarity_rank
					  FROM profile_trophies p JOIN trophies t USING (service, set_id, trophy_id)
					  JOIN library_games g ON (g.uid, g.game_id, g.trophy_set_id) = (p.uid, p.game_id, p.set_id)
					  WHERE p.uid = :uid AND p.account_id = :account AND p.earned IS TRUE
					    AND p.service = coalesce(g.trophy_service,
					      CASE WHEN 'PS5' = ANY(string_to_array(g.platform, ',')) THEN 'trophy2' ELSE 'trophy' END)
					)
					SELECT * FROM ranked WHERE (type = 'platinum' AND grade_rank <= 5)
					  OR (earned_rate IS NOT NULL AND rarity_rank <= 5)
					ORDER BY game_id, trophy_id
					""")
			.param("uid", owner.uid())
			.param("account", owner.accountId())
			.query((row, index) -> {
				String gameId = row.getString("game_id");
				var game = games.get(gameId);
				return game == null ? null
						: new Highlight(PublicGame.from(game), row.getInt("trophy_id"), row.getString("name"),
								row.getString("image_url"), row.getString("type"), row.getString("earned_at"),
								row.getObject("earned_rate", Double.class));
			})
			.list()
			.stream()
			.filter(Objects::nonNull)
			.toList();
	}

	private static ApiFailure missing() {
		return new ApiFailure("public_profile_not_found", 404);
	}

}
