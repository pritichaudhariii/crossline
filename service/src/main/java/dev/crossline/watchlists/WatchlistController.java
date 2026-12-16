package dev.crossline.watchlists;

import dev.crossline.evaluation.FollowedSymbols;
import dev.crossline.evaluation.PriceBoard;
import dev.crossline.evaluation.Quote;
import dev.crossline.web.CurrentUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Objects;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/watchlists")
class WatchlistController {
    private static final int MAX_LISTS = 20;
    private static final int MAX_SYMBOLS = 50;

    private final WatchlistRepository watchlists;
    private final FollowedSymbols followed;
    private final PriceBoard prices;

    WatchlistController(WatchlistRepository watchlists, FollowedSymbols followed, PriceBoard prices) {
        this.watchlists = watchlists;
        this.followed = followed;
        this.prices = prices;
    }

    record NewWatchlist(@NotBlank @Size(max = 40) String name) {}

    /** {@code quotes} holds the last price of each symbol that has traded since the service started. */
    record WatchlistView(long id, String name, List<String> symbols, List<Quote> quotes) {}

    @GetMapping
    List<WatchlistView> list(@AuthenticationPrincipal Jwt jwt) {
        return watchlists.findByUserIdOrderById(CurrentUser.id(jwt)).stream().map(this::view).toList();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    WatchlistView create(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody NewWatchlist request) {
        long userId = CurrentUser.id(jwt);
        if (watchlists.countByUserId(userId) >= MAX_LISTS) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "You can have up to " + MAX_LISTS + " watchlists.");
        }
        try {
            return view(watchlists.saveAndFlush(new Watchlist(userId, request.name().trim())));
        } catch (DataIntegrityViolationException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "You already have a watchlist with that name.");
        }
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@AuthenticationPrincipal Jwt jwt, @PathVariable long id) {
        watchlists.delete(find(jwt, id));
        followed.refresh();
    }

    @PutMapping("/{id}/symbols/{symbol}")
    WatchlistView add(@AuthenticationPrincipal Jwt jwt, @PathVariable long id,
                      @PathVariable @Pattern(regexp = "[A-Z.]{1,8}", message = "is not a ticker symbol") String symbol) {
        Watchlist list = find(jwt, id);
        followed.requireAvailable(symbol);
        if (list.symbols.size() >= MAX_SYMBOLS) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A watchlist holds up to " + MAX_SYMBOLS + " symbols.");
        }
        list.symbols.add(symbol);
        Watchlist saved = watchlists.save(list);
        followed.refresh();
        return view(saved);
    }

    @DeleteMapping("/{id}/symbols/{symbol}")
    WatchlistView remove(@AuthenticationPrincipal Jwt jwt, @PathVariable long id, @PathVariable String symbol) {
        Watchlist list = find(jwt, id);
        list.symbols.remove(symbol);
        Watchlist saved = watchlists.save(list);
        followed.refresh();
        return view(saved);
    }

    private Watchlist find(Jwt jwt, long id) {
        return watchlists.findByIdAndUserId(id, CurrentUser.id(jwt))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No such watchlist."));
    }

    private WatchlistView view(Watchlist list) {
        List<String> symbols = list.symbols.stream().sorted().toList();
        List<Quote> quotes = symbols.stream().map(prices::lastTrade).filter(Objects::nonNull).map(Quote::of).toList();
        return new WatchlistView(list.id, list.name, symbols, quotes);
    }
}
