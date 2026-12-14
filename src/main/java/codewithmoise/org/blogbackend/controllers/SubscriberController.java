package  codewithmoise.org.blogbackend.controllers;


import codewithmoise.org.blogbackend.services.SubscriberService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/notify")
public class SubscriberController {
    private final SubscriberService subscriberService;

    public SubscriberController(SubscriberService subscriberService){
       this.subscriberService = subscriberService;
    }
    @PostMapping("/")
    public void recordSubscriber(){

    }


}