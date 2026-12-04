package io.example.polymon.rest;

import io.example.polymon.model.Experiment;
import io.example.third_party.spring.RestController;
import io.example.third_party.spring.RequestMapping;
import io.example.third_party.spring.GetMapping;
import io.example.third_party.spring.PostMapping;
import io.example.third_party.spring.PathVariable;
import io.example.third_party.spring.RequestBody;

@RestController
@RequestMapping("/api/experiments")
public class ExperimentController {

    @GetMapping("/{id}")
    public Experiment getExperiment(@PathVariable long id) {
        return null;
    }

    @PostMapping
    public Experiment createExperiment(@RequestBody Experiment experiment) {
        return null;
    }

    @GetMapping
    public List<Experiment> listExperiments() {
        return List.of();
    }
}
