package com.fancode.aggregator.matchread.controller;

import com.fancode.aggregator.matchread.model.CommentaryView;
import com.fancode.aggregator.matchread.model.MatchPage;
import com.fancode.aggregator.matchread.model.MatchView;
import com.fancode.aggregator.matchread.service.MatchReadService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;

@RestController
@RequestMapping("/matches")
public class MatchReadController {
    private final MatchReadService reads;

    public MatchReadController(MatchReadService reads) {
        this.reads = reads;
    }

    @GetMapping
    public MatchPage matches(@RequestParam Optional<String> status,
                             @RequestParam(defaultValue = "50") int pageSize,
                             @RequestParam Optional<String> pageToken) {
        return reads.matches(status, pageSize, pageToken);
    }

    @GetMapping("/{id}")
    public MatchView match(@PathVariable String id) {
        return reads.match(id).orElseThrow(() -> new MatchNotFound(id));
    }

    @GetMapping("/{id}/score")
    public MatchView.ScoreView score(@PathVariable String id) {
        return reads.score(id).orElseThrow(() -> new MatchNotFound(id));
    }

    @GetMapping("/{id}/commentary")
    public CommentaryView commentary(@PathVariable String id, @RequestParam(defaultValue = "50") int pageSize,
                                     @RequestParam Optional<String> pageToken) {
        return reads.commentary(id, pageSize, pageToken).orElseThrow(() -> new MatchNotFound(id));
    }

    @ExceptionHandler(MatchNotFound.class)
    ProblemDetail matchNotFound(MatchNotFound failure) {
        var problem = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, "No match exists for the requested ID.");
        problem.setTitle("Match not found");
        problem.setProperty("code", "match_not_found");
        problem.setProperty("matchId", failure.matchId);
        return problem;
    }

    @ExceptionHandler(ResponseStatusException.class)
    ProblemDetail invalidQuery(ResponseStatusException failure) {
        var problem = failure.getBody();
        problem.setProperty("code", "invalid_query");
        return problem;
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ProblemDetail invalidParameter(MethodArgumentTypeMismatchException failure) {
        return invalidQuery(new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "Invalid value for " + failure.getName() + "."));
    }

    private static final class MatchNotFound extends RuntimeException {
        private final String matchId;

        private MatchNotFound(String matchId) {
            this.matchId = matchId;
        }
    }
}
