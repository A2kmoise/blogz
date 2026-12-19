package codewithmoise.org.blogbackend.repository;

import codewithmoise.org.blogbackend.models.Subscribers;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SubscriberRepository extends JpaRepository<Subscribers, Integer> {
    void deleteByEmail(String email);
}