package com.jobsearcher.scraper;

import com.jobsearcher.model.NoFluffJobsLocationMap;
import com.jobsearcher.repository.NoFluffJobsLocationMapRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class NoFluffJobsLocationMapInitializer implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(NoFluffJobsLocationMapInitializer.class);

    private static final List<NoFluffJobsLocationMap> DEFAULTS = List.of(
        // Polish voivodeships (NFJ uses English region slugs)
        e("lower-silesian",       "Dolnośląskie"),
        e("kuyavian-pomeranian",  "Kujawsko-Pomorskie"),
        e("lublin",               "Lubelskie"),
        e("lubusz",               "Lubuskie"),
        e("lodz",                 "Łódź"),
        e("lesser-poland",        "Małopolska"),
        e("masovian",             "Mazowieckie"),
        e("opole",                "Opolskie"),
        e("subcarpathian",        "Podkarpackie"),
        e("podlaskie",            "Podlaskie"),
        e("pomeranian",           "Pomorskie"),
        e("silesian",             "Śląskie"),
        e("holy-cross",           "Świętokrzyskie"),
        e("warmian-masurian",     "Warmińsko-Mazurskie"),
        e("greater-poland",       "Wielkopolska"),
        e("west-pomeranian",      "Zachodniopomorskie"),
        // Special
        e("Remote",               "Remote"),
        // Cities (Polish names as they appear in NFJ posting ids)
        e("Warszawa",             "Warszawa"),
        e("Kraków",               "Kraków"),
        e("Wrocław",              "Wrocław"),
        e("Gdańsk",               "Gdańsk"),
        e("Poznań",               "Poznań"),
        e("Łódź",                 "Łódź"),
        e("Katowice",             "Katowice"),
        e("Szczecin",             "Szczecin"),
        e("Bydgoszcz",            "Bydgoszcz"),
        e("Lublin",               "Lublin"),
        e("Rzeszów",              "Rzeszów"),
        e("Białystok",            "Białystok"),
        e("Gdynia",               "Gdynia"),
        e("Częstochowa",          "Częstochowa"),
        e("Toruń",                "Toruń"),
        e("Kielce",               "Kielce"),
        e("Radom",                "Radom"),
        e("Sosnowiec",            "Sosnowiec"),
        e("Gliwice",              "Gliwice"),
        e("Zabrze",               "Zabrze"),
        e("Bytom",                "Bytom"),
        e("Opole",                "Opole"),
        e("Olsztyn",              "Olsztyn"),
        e("Gorzów Wielkopolski",  "Gorzów Wielkopolski"),
        e("Zielona Góra",         "Zielona Góra"),
        e("Bielsko-Biała",        "Bielsko-Biała"),
        e("Rybnik",               "Rybnik"),
        e("Tychy",                "Tychy"),
        e("Tarnów",               "Tarnów"),
        e("Koszalin",             "Koszalin"),
        e("Słupsk",               "Słupsk"),
        // English city name variants used by NFJ in some posting ids
        e("Warsaw",               "Warszawa"),
        e("Cracow",               "Kraków"),
        e("Piła",                 "Piła"),
        e("Budapest",             "Budapest"),
        e("Poland",               "Poland"),
        e("Polska",               "Polska")
    );

    private final NoFluffJobsLocationMapRepository repo;

    public NoFluffJobsLocationMapInitializer(NoFluffJobsLocationMapRepository repo) {
        this.repo = repo;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (repo.count() == 0) {
            repo.saveAll(DEFAULTS);
            log.info("NoFluffJobs location map: seeded {} default entries", DEFAULTS.size());
        }
    }

    private static NoFluffJobsLocationMap e(String urlLocation, String realLocation) {
        return new NoFluffJobsLocationMap(urlLocation, realLocation);
    }
}
