package dev.trophybuddy.api.library;

import dev.trophybuddy.api.account.PsnConnections;
import dev.trophybuddy.api.psn.PsnClient;
import dev.trophybuddy.api.support.ApiFailure;
import dev.trophybuddy.api.support.OperationLeases;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

@Service
class LibrarySync {

	private final PsnClient psn;

	private final LibraryWriter writer;

	private final OperationLeases leases;

	private final PsnConnections connections;

	LibrarySync(PsnClient psn, LibraryWriter writer, OperationLeases leases, PsnConnections connections) {
		this.psn = psn;
		this.writer = writer;
		this.leases = leases;
		this.connections = connections;
	}

	LibrarySnapshot synchronize(String uid) {
		var link = connections.requireLink(uid);
		try {
			return leases.execute("library:" + uid, 600, 15, operation -> {
				LibrarySnapshot snapshot = psn.importLibrary(link.accountId());
				writer.publish(uid, snapshot, operation, link);
				return new LibrarySnapshot(snapshot.version(), snapshot.profile(), snapshot.syncedAt(),
						snapshot.games().stream().filter(game -> game.trophySetId() != null).toList());
			});
		}
		catch (DataAccessException | ArithmeticException failure) {
			throw new ApiFailure("library_sync_failed");
		}
	}

}
