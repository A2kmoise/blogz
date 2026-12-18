package  codewithmoise.org.blogbackend.controllers;


import codewithmoise.org.blogbackend.services.SubscriberService;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/subscribers")
public class SubscriberController {
    private final SubscriberService subscriberService;

    public SubscriberController(SubscriberService subscriberService){
       this.subscriberService = subscriberService;
    }

    @PostMapping("/subscribe")
    public ResponseEntity<String> subscribe(@RequestBody Subscribers subscriber) {
        subscriberService.addSubscriber(subscriber);
        return ResponseEntity.ok("Subscribed successfully");
    }

    @DeleteMapping("/unsubscribe/{email}")
    public ResponseEntity<String> unsubscribe(@PathVariable String email) {
        subscriberService.removeSubscriber(email);
        return ResponseEntity.ok("Unsubscribed successfully");
    }

    @GetMapping
    public ResponseEntity<List<Subscribers>> getAllSubscribers() {
        return ResponseEntity.ok(subscriberService.getAllSubscribers());
    }
}