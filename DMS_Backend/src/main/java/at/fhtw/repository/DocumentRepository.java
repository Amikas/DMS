package at.fhtw.repository;

import at.fhtw.entity.Document;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Optional;

@Repository
public interface DocumentRepository extends JpaRepository<Document, Long> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select document from Document document where document.id = :id")
    Optional<Document> findForTagUpdate(@Param("id") Long id);

    @Modifying
    @Query("""
            update Document d set d.summary = :summary, d.summaryStartedAt = null, d.updatedAt = :updatedAt
            where d.id = :id and d.filePath = :objectKey and d.summary is null
            """)
    int storeSummary(@Param("id") long id, @Param("objectKey") String objectKey,
                     @Param("summary") String summary, @Param("updatedAt") LocalDateTime updatedAt);

    @Modifying
    @Query("""
            update Document d set d.summaryStartedAt = :startedAt
            where d.id = :id and d.filePath = :objectKey and d.summary is null
            """)
    int setSummaryStartedAt(@Param("id") long id, @Param("objectKey") String objectKey,
                            @Param("startedAt") Instant startedAt);
}
