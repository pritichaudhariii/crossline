package dev.crossline.watchlists;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OrderBy;
import java.util.LinkedHashSet;
import java.util.Set;

@Entity
class Watchlist {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id;
    long userId;
    String name;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "watchlist_symbol", joinColumns = @JoinColumn(name = "watchlist_id"))
    @Column(name = "symbol")
    @OrderBy
    Set<String> symbols = new LinkedHashSet<>();

    protected Watchlist() {}

    Watchlist(long userId, String name) {
        this.userId = userId;
        this.name = name;
    }
}
