package io.example.polymon.rest;

import io.example.third_party.spring.GetMapping;
import io.example.third_party.spring.RequestMapping;
import io.example.third_party.spring.RequestMethod;
import io.example.third_party.spring.RestController;

/** A class prefix, and verbs given through @RequestMapping(method = ...). */
@RestController
@RequestMapping("/api/admin")
public class AdminController {

    @GetMapping("/stats")
    public Object stats() {
        return null;
    }

    @RequestMapping(path = "/experiments/{id}", method = RequestMethod.DELETE)
    public void purge(long id) {
        // Stub
    }

    @RequestMapping(value = "/cache", method = {RequestMethod.POST, RequestMethod.PUT})
    public void refreshCache() {
        // Stub
    }
}
