package vn.thanhtuanle.leaderboard;

import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import vn.thanhtuanle.contest.dto.ScoreboardUser;
import vn.thanhtuanle.leaderboard.LeaderboardRepository.Standing;
import vn.thanhtuanle.oj.common.identity.PublicUser;
import vn.thanhtuanle.oj.common.identity.PublicUserClient;
import vn.thanhtuanle.oj.common.web.payload.PageResponse;
import vn.thanhtuanle.oj.common.web.payload.PageSizes;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/** Users by public problems solved. The same for every caller, so one copy serves them all. */
@Service
@RequiredArgsConstructor
public class LeaderboardService {

    /** The endpoint is anonymous and its query reads every verdict: at most one query per this long. */
    static final Duration MAX_AGE = Duration.ofSeconds(60);

    private record Snapshot(Instant takenAt, List<Standing> standings) {
    }

    private final LeaderboardRepository repository;
    private final PublicUserClient publicUsers;
    private final Clock clock;

    private Snapshot snapshot;

    /** A user identity does not know, or cannot be asked about now, is listed without a name. */
    public PageResponse<LeaderboardRow> page(int page, int size) {
        PageRequest request = PageRequest.of(page, PageSizes.cap(size));
        List<Standing> all = standings();
        List<Standing> shown = all.stream().skip(request.getOffset()).limit(request.getPageSize()).toList();
        Map<UUID, PublicUser> users = shown.isEmpty() ? Map.of()
                : publicUsers.byIds(shown.stream().map(Standing::userId).collect(Collectors.toSet()));
        List<LeaderboardRow> rows = shown.stream().map(s -> row(s, users.get(s.userId()))).toList();
        return PageResponse.of(new PageImpl<>(rows, request, all.size()));
    }

    /** One caller reads the database at a time; the others wait for its answer instead of asking too. */
    private synchronized List<Standing> standings() {
        Instant now = clock.instant();
        // shortcut: every ranked user in memory (some 50 bytes each), page in SQL when they reach the millions
        if (snapshot == null || !now.isBefore(snapshot.takenAt().plus(MAX_AGE))) {
            snapshot = new Snapshot(now, repository.standings(now));
        }
        return snapshot.standings();
    }

    private static LeaderboardRow row(Standing s, PublicUser user) {
        return new LeaderboardRow(s.rank(), new ScoreboardUser(s.userId(), user == null ? null : user.username(),
                user == null ? null : user.name()), s.solved());
    }
}
