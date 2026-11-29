package com.fancode.aggregator.matchread.service;

import com.fancode.aggregator.domain.MatchStatuses;
import com.fancode.aggregator.matchread.model.CommentaryView;
import com.fancode.aggregator.matchread.model.MatchPage;
import com.fancode.aggregator.matchread.model.MatchView;
import com.fancode.aggregator.matchread.repository.MatchReadRepository;
import com.fancode.aggregator.util.JsonCodec;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.util.Base64;
import java.util.List;
import java.util.Optional;

@Service
public class MatchReadService {
    private final MatchReadRepository repository;
    private final JsonCodec json;

    public MatchReadService(MatchReadRepository repository, JsonCodec json) {
        this.repository = repository;
        this.json = json;
    }

    public MatchPage matches(Optional<String> status, int pageSize, Optional<String> pageToken) {
        if (status.filter(value -> !MatchStatuses.isValid(value)).isPresent()) {
            throw badQuery("Unknown match status.");
        }
        validatePageSize(pageSize);
        String scope = "matches:" + status.orElse("null");
        var cursor = pageToken.map(token -> readCursor(token, scope, false));
        var matches = repository.listMatches(status, cursor.map(Cursor::id), pageSize + 1);
        if (matches.size() <= pageSize) {
            return new MatchPage(matches, null);
        }
        var page = List.copyOf(matches.subList(0, pageSize));
        return new MatchPage(page, writeCursor(new Cursor(scope, page.getLast().matchId(), null)));
    }

    public Optional<MatchView> match(String id) {
        return repository.findMatch(id);
    }

    public Optional<MatchView.ScoreView> score(String id) {
        return match(id).map(m -> new MatchView.ScoreView(m.status(), m.score()));
    }

    public Optional<CommentaryView> commentary(String id, int pageSize, Optional<String> pageToken) {
        validatePageSize(pageSize);
        String scope = "commentary:" + id;
        var cursor = pageToken.map(token -> readCursor(token, scope, true));
        return repository.findCommentary(id, cursor.map(Cursor::sequence),
                cursor.map(Cursor::id), pageSize + 1).map(result -> {
                    var items = result.items();
                    var page = items.subList(0, Math.min(items.size(), pageSize));
                    String next = null;
                    if (items.size() > pageSize) {
                        var oldest = page.getLast();
                        next = writeCursor(new Cursor(scope, oldest.ballId(), oldest.sequence()));
                    }
                    return new CommentaryView(result.available(), List.copyOf(page.reversed()), next);
                });
    }

    private static void validatePageSize(int pageSize) {
        if (pageSize < 1 || pageSize > 100) {
            throw badQuery("pageSize must be between 1 and 100.");
        }
    }

    private Cursor readCursor(String token, String scope, boolean needsSequence) {
        try {
            var cursor = json.readRequired(Base64.getUrlDecoder().decode(token), Cursor.class);
            if (scope.equals(cursor.scope()) && cursor.id() != null
                    && (needsSequence ? cursor.sequence() != null && cursor.sequence() >= 0 : cursor.sequence() == null)) {
                return cursor;
            }
        } catch (IOException | IllegalArgumentException ignored) {
            // Malformed tokens receive the same client error as tokens for a different query.
        }
        throw badQuery("Invalid pageToken for this request.");
    }

    private String writeCursor(Cursor cursor) {
        try {
            return Base64.getUrlEncoder().withoutPadding().encodeToString(json.writeBytes(cursor));
        } catch (IOException e) {
            throw new IllegalStateException("Could not serialize a page token", e);
        }
    }

    private static ResponseStatusException badQuery(String detail) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, detail);
    }

    private record Cursor(String scope, String id, Long sequence) {}
}
