package codewithmoise.org.blogbackend.models;

import jakarta.persistence.*;
import lombok.Data;

@Entity
@Table(name = "subscribers")
@Data
public class Subscribers {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private int id;

    @Column(name = "subEmail", unique = true)
    private String email;

    public Subscribers(){}
}

