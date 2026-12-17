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
}