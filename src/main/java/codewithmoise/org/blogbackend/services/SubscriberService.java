package codewithmoise.org.blogbackend.services;

import codewithmoise.org.blogbackend.models.Blog;
import codewithmoise.org.blogbackend.models.Subscribers;
import codewithmoise.org.blogbackend.repository.SubscriberRepository;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class SubscriberService {
    private final SubscriberRepository subscriberRepository;
    private final EmailService emailService;

    public SubscriberService(SubscriberRepository subscriberRepository, EmailService emailService) {
        this.subscriberRepository = subscriberRepository;
        this.emailService = emailService;
    }

    public List<Subscribers> getAllSubscribers() {
        return subscriberRepository.findAll();
    }

    public void sendNotification(Blog blog) {
        List<Subscribers> subscribers = getAllSubscribers();
        for (Subscribers subscriber : subscribers) {
            emailService.sendBlogPublishedNotification(
                    subscriber.getEmail(),
                    blog.getTitle(),
                    "http://localhost:3000/blogs/" + blog.getId(),
                    blog.getAuthor().getAuthorName()
            );
        }
    }

    public void addSubscriber(Subscribers subscriber) {
        subscriberRepository.save(subscriber);
    }

    public void removeSubscriber(String email) {
        subscriberRepository.deleteByEmail(email);
    }
}