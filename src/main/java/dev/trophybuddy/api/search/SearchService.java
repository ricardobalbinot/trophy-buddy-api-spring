package dev.trophybuddy.api.search;

import dev.trophybuddy.api.support.ApiFailure;
import java.util.List;
import java.util.Locale;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
class SearchService {

	private static final int MAX_RESULTS = 6;

	private final JdbcClient jdbc;

	SearchService(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	record Result<T>(String type, List<T> items) {
	}

	record Game(String slug, String title, String platform, String coverUrl, boolean hasGuide) {
	}

	record Player(String profileId, String onlineId, String avatarUrl) {
	}

	/**
	 * Search persisted public data only. A leading @ selects players; short queries
	 * return no suggestions without touching provider APIs or scanning product tables.
	 */
	Result<?> search(String input) {
		String query = input.strip().toLowerCase(Locale.ROOT);
		if (input.length() > 120 || query.codePoints().anyMatch(Character::isISOControl)) {
			throw new ApiFailure("invalid_search_query", 400);
		}
		if (query.startsWith("@")) {
			return players(query.substring(1));
		}
		return games(query);
	}

	private Result<Game> games(String query) {
		if (query.length() < 2) {
			return new Result<>("games", List.of());
		}
		List<Game> items = jdbc.sql("""
				SELECT e.slug, e.title, e.platform, e.cover_url,
				       EXISTS(SELECT 1 FROM public_guide_revisions g WHERE g.slug = e.slug) AS has_guide
				FROM public_game_editions e
				WHERE strpos(lower(e.title), :query) > 0
				ORDER BY CASE WHEN lower(e.title) = :query THEN 0
				         WHEN starts_with(lower(e.title), :query) THEN 1 ELSE 2 END,
				         lower(e.title), e.slug
				LIMIT :limit
				""")
			.param("query", query)
			.param("limit", MAX_RESULTS)
			.query((row, index) -> new Game(row.getString("slug"), row.getString("title"), row.getString("platform"),
					row.getString("cover_url"), row.getBoolean("has_guide")))
			.list();
		return new Result<>("games", items);
	}

	private Result<Player> players(String query) {
		if (!query.matches("[a-z0-9_-]{2,32}")) {
			return new Result<>("profiles", List.of());
		}
		List<Player> items = jdbc.sql("""
				SELECT c.public_slug, coalesce(p.online_id, c.online_id) AS online_id,
				       coalesce(nullif(c.avatar_override, ''), p.avatar_url) AS avatar_url
				FROM psn_connections c LEFT JOIN psn_profiles p ON p.account_id = c.account_id
				WHERE c.public_slug IS NOT NULL
				  AND (strpos(c.public_slug, :query) > 0
				    OR strpos(lower(coalesce(p.online_id, c.online_id)), :query) > 0)
				ORDER BY CASE WHEN c.public_slug = :query OR lower(coalesce(p.online_id, c.online_id)) = :query THEN 0
				         WHEN starts_with(c.public_slug, :query)
				           OR starts_with(lower(coalesce(p.online_id, c.online_id)), :query) THEN 1 ELSE 2 END,
				         lower(coalesce(p.online_id, c.online_id)), c.public_slug
				LIMIT :limit
				""")
			.param("query", query)
			.param("limit", MAX_RESULTS)
			.query((row, index) -> new Player(row.getString("public_slug"), row.getString("online_id"),
					row.getString("avatar_url")))
			.list();
		return new Result<>("profiles", items);
	}

}
