package dev.trophybuddy.api.account;

import dev.trophybuddy.api.psn.PsnClient;
import dev.trophybuddy.api.support.ApiFailure;
import dev.trophybuddy.api.support.OperationLeases;
import java.security.SecureRandom;
import java.time.OffsetDateTime;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class PsnConnections {

	private static final Set<String> RESERVED_SLUGS = Set.of("api", "games", "library", "profile", "terms", "policy",
			"trophies", "images", "login", "welcome");

	private final JdbcClient jdbc;

	private final PsnClient psn;

	private final OperationLeases leases;

	private final TransactionTemplate transactions;

	private final SecureRandom random = new SecureRandom();

	PsnConnections(JdbcClient jdbc, PsnClient psn, OperationLeases leases, TransactionTemplate transactions) {
		this.jdbc = jdbc;
		this.psn = psn;
		this.leases = leases;
		this.transactions = transactions;
	}

	record Challenge(String accountId, String onlineId, String code) {
	}

	record Pending(String onlineId, String code, OffsetDateTime expiresAt) {
	}

	public record Link(String accountId, String onlineId, OffsetDateTime verifiedAt) {
	}

	public record Appearance(String profileId, String fullName, String avatarUrl, String bannerUrl) {
	}

	record Account(String displayName, Link psn, Pending pending, String publicSlug, Appearance appearance) {
	}

	Account account(String uid) {
		return jdbc
			.sql("""
					SELECT u.display_name, l.account_id, coalesce(p.online_id, l.online_id) AS linked_online_id,
					       l.verified_at, l.public_slug, l.profile_id, l.public_full_name, l.avatar_override, l.banner_override,
					       c.online_id, c.code, c.expires_at
					FROM users u
					LEFT JOIN psn_connections l ON l.uid = u.uid
					LEFT JOIN psn_profiles p ON p.account_id = l.account_id
					LEFT JOIN psn_connection_challenges c ON c.uid = u.uid AND c.expires_at > clock_timestamp()
					WHERE u.uid = :uid
					""")
			.param("uid", uid)
			.query((row, index) -> {
				var verifiedAt = row.getObject("verified_at", OffsetDateTime.class);
				var expiresAt = row.getObject("expires_at", OffsetDateTime.class);
				var link = verifiedAt == null ? null
						: new Link(row.getString("account_id"), row.getString("linked_online_id"), verifiedAt);
				var pending = expiresAt == null ? null
						: new Pending(row.getString("online_id"), row.getString("code"), expiresAt);
				var appearance = new Appearance(row.getString("profile_id"), row.getString("public_full_name"),
						row.getString("avatar_override"), row.getString("banner_override"));
				return new Account(row.getString("display_name"), link, pending, row.getString("public_slug"),
						appearance);
			})
			.optional()
			.orElse(new Account(null, null, null, null, new Appearance(null, null, null, null)));
	}

	/** Persist public presentation only for the server-verified PSN connection. */
	Account customize(String uid, Appearance appearance) {
		String slug = appearance.profileId() == null ? "" : appearance.profileId().strip().toLowerCase(Locale.ROOT);
		if (!slug.matches("[a-z][a-z0-9_-]{2,31}") || RESERVED_SLUGS.contains(slug)) {
			throw new ApiFailure("public_profile_address_unavailable", 422);
		}
		String name = appearance.fullName() == null ? "" : appearance.fullName().strip();
		if (name.length() > 100 || name.codePoints().anyMatch(Character::isISOControl)) {
			throw new ApiFailure("invalid_display_name", 422);
		}
		String avatar = imageUrl(appearance.avatarUrl());
		String banner = imageUrl(appearance.bannerUrl());
		try {
			return transactions.execute(status -> {
				lockUser(uid);
				requireLink(uid);
				boolean taken = jdbc.sql("""
						SELECT EXISTS(SELECT 1 FROM psn_connections
						WHERE uid <> :uid AND (profile_id = :slug OR public_slug = :slug))
						""").param("uid", uid).param("slug", slug).query(Boolean.class).single();
				if (taken) {
					throw new ApiFailure("public_profile_address_unavailable", 409);
				}
				jdbc.sql("""
						UPDATE psn_connections SET profile_id = :slug,
						public_slug = :slug,
						public_full_name = :name, avatar_override = :avatar, banner_override = :banner
						WHERE uid = :uid
						""")
					.param("uid", uid)
					.param("slug", slug)
					.param("name", name)
					.param("avatar", avatar)
					.param("banner", banner)
					.update();
				return account(uid);
			});
		}
		catch (DuplicateKeyException collision) {
			throw new ApiFailure("public_profile_address_unavailable", 409);
		}
	}

	private static String imageUrl(String input) {
		String value = input == null ? "" : input.strip();
		if (value.isEmpty()) {
			return value;
		}
		try {
			var uri = java.net.URI.create(value);
			if (value.length() <= 2048 && "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null
					&& uri.getUserInfo() == null) {
				return value;
			}
		}
		catch (IllegalArgumentException ignored) {
			// Invalid URLs cannot be published as profile artwork.
		}
		throw new ApiFailure("invalid_profile_image", 422);
	}

	Account rename(String uid, String name) {
		jdbc.sql("""
				INSERT INTO users(uid, display_name) VALUES (:uid, :name)
				ON CONFLICT(uid) DO UPDATE SET display_name = excluded.display_name
				""").param("uid", uid).param("name", name).update();
		return account(uid);
	}

	/** Bind the challenge to the stable Sony account before issuing the public code. */
	Account start(String uid, String onlineId) {
		return leases.execute("psn-link:" + uid, 60, 3, operation -> {
			requireUnlinked(uid);
			String accountId = psn.resolvePublicAccount(onlineId);
			for (int attempt = 0; attempt < 3; attempt++) {
				try {
					return transactions.execute(status -> {
						leases.fence("psn-link:" + uid, operation);
						lockUser(uid);
						requireUnlinked(uid);
						jdbc.sql(
								"""
										INSERT INTO psn_connection_challenges(uid, account_id, online_id, code, expires_at)
										VALUES (:uid, :account, :online, :code, clock_timestamp() + interval '30 minutes')
										ON CONFLICT(uid) DO UPDATE SET account_id = excluded.account_id,
										    online_id = excluded.online_id, code = excluded.code, expires_at = excluded.expires_at
										""")
							.param("uid", uid)
							.param("account", accountId)
							.param("online", onlineId)
							.param("code", newCode())
							.update();
						leases.release("psn-link:" + uid, operation, 3);
						return account(uid);
					});
				}
				catch (DuplicateKeyException collision) {
					if (attempt == 2) {
						throw collision;
					}
				}
			}
			throw new IllegalStateException("Challenge generation did not complete");
		});
	}

	/**
	 * Keep the challenge usable after a mismatched bio and consume it only when linking
	 * succeeds.
	 */
	Account verify(String uid) {
		String resource = "psn-link:" + uid;
		return leases.execute(resource, 60, 3, operation -> {
			var challenge = activeChallenge(uid);
			var profile = psn.publicProfile(challenge.accountId(), challenge.onlineId());
			if (!containsCode(profile.aboutMe(), challenge.code())) {
				throw new ApiFailure("psn_code_missing", 422);
			}
			return transactions.execute(status -> {
				leases.fence(resource, operation);
				lockUser(uid);
				requireUnlinked(uid);
				int consumed = jdbc.sql("""
						DELETE FROM psn_connection_challenges
						WHERE uid = :uid AND code = :code AND expires_at > clock_timestamp()
						""").param("uid", uid).param("code", challenge.code()).update();
				if (consumed != 1) {
					throw new ApiFailure("psn_challenge_expired", 409);
				}
				connectPublicProfile(uid, challenge.accountId(), profile.onlineId());
				jdbc.sql("DELETE FROM libraries WHERE uid = :uid AND account_id <> :account")
					.param("uid", uid)
					.param("account", challenge.accountId())
					.update();
				leases.release(resource, operation, 0);
				return account(uid);
			});
		});
	}

	/**
	 * Allocate a public address on verification; route or address collisions never expose
	 * internal IDs.
	 */
	private void connectPublicProfile(String uid, String accountId, String onlineId) {
		String base = onlineId.toLowerCase(Locale.ROOT);
		if (RESERVED_SLUGS.contains(base) || !base.matches("[a-z][a-z0-9_-]{2,31}")) {
			base = "player";
		}
		for (int attempt = 0; attempt < 8; attempt++) {
			String slug = attempt == 0 ? base
					: base.substring(0, Math.min(base.length(), 25)) + "-" + randomLetters(6).toLowerCase(Locale.ROOT);
			int linked = jdbc.sql("""
					INSERT INTO psn_connections(uid, account_id, online_id, profile_id, public_slug)
					VALUES (:uid, :account, :online, :slug, :slug) ON CONFLICT DO NOTHING
					""")
				.param("uid", uid)
				.param("account", accountId)
				.param("online", onlineId)
				.param("slug", slug)
				.update();
			if (linked == 1) {
				return;
			}
			if (jdbc.sql("SELECT EXISTS(SELECT 1 FROM psn_connections WHERE account_id = :account)")
				.param("account", accountId)
				.query(Boolean.class)
				.single()) {
				throw new ApiFailure("psn_already_linked", 409);
			}
		}
		throw new ApiFailure("public_profile_address_unavailable", 409);
	}

	Account unlink(String uid) {
		return transactions.execute(status -> {
			lockUser(uid);
			jdbc.sql("DELETE FROM psn_connection_challenges WHERE uid = :uid").param("uid", uid).update();
			int removed = jdbc.sql("DELETE FROM psn_connections WHERE uid = :uid").param("uid", uid).update();
			if (removed > 0) {
				jdbc.sql("DELETE FROM libraries WHERE uid = :uid").param("uid", uid).update();
			}
			return account(uid);
		});
	}

	public Link requireLink(String uid) {
		var link = account(uid).psn();
		if (link == null) {
			throw new ApiFailure("psn_connection_required", 403);
		}
		return link;
	}

	/**
	 * Serialize library writes with connection changes and reject an in-flight sync after
	 * relinking.
	 */
	public void requireCurrentLink(String uid, Link expected) {
		lockUser(uid);
		var current = requireLink(uid);
		if (!expected.accountId().equals(current.accountId()) || !expected.verifiedAt().equals(current.verifiedAt())) {
			throw new ApiFailure("psn_connection_required", 403);
		}
	}

	private Challenge activeChallenge(String uid) {
		return jdbc.sql("""
				SELECT account_id, online_id, code FROM psn_connection_challenges
				WHERE uid = :uid AND expires_at > clock_timestamp()
				""")
			.param("uid", uid)
			.query((row, index) -> new Challenge(row.getString("account_id"), row.getString("online_id"),
					row.getString("code")))
			.optional()
			.orElseThrow(() -> new ApiFailure("psn_challenge_expired", 409));
	}

	private void requireUnlinked(String uid) {
		if (account(uid).psn() != null) {
			throw new ApiFailure("psn_already_linked", 409);
		}
	}

	private void lockUser(String uid) {
		jdbc.sql("INSERT INTO users(uid) VALUES (:uid) ON CONFLICT DO NOTHING").param("uid", uid).update();
		jdbc.sql("SELECT uid FROM users WHERE uid = :uid FOR UPDATE").param("uid", uid).query(String.class).single();
	}

	private String newCode() {
		return "BUDDY-" + randomLetters(6);
	}

	private String randomLetters(int length) {
		var code = new StringBuilder(length);
		for (int i = 0; i < length; i++) {
			code.append((char) ('A' + random.nextInt(26)));
		}
		return code.toString();
	}

	static boolean containsCode(String bio, String code) {
		return Pattern.compile("(?<![\\p{L}\\p{N}_-])" + Pattern.quote(code) + "(?![\\p{L}\\p{N}_-])")
			.matcher(bio)
			.find();
	}

}
