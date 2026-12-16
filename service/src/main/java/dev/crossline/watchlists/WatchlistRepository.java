package dev.crossline.watchlists;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

interface WatchlistRepository extends JpaRepository<Watchlist, Long> {
    @EntityGraph(attributePaths = "symbols")
    List<Watchlist> findByUserIdOrderById(long userId);

    Optional<Watchlist> findByIdAndUserId(long id, long userId);

    long countByUserId(long userId);
}
