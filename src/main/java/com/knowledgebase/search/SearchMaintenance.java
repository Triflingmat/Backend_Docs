package com.knowledgebase.search;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "kb.search.rebuild-on-startup", havingValue = "true")
public class SearchMaintenance implements ApplicationRunner {
    private final SearchService search;

    public SearchMaintenance(SearchService search) {
        this.search = search;
    }

    @Override
    public void run(ApplicationArguments args) {
        search.rebuild();
    }
}
