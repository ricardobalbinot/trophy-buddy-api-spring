package dev.trophybuddy.api.search;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
class SearchController {

	private final SearchService search;

	SearchController(SearchService search) {
		this.search = search;
	}

	@GetMapping("/api/v1/search")
	ResponseEntity<SearchService.Result<?>> suggestions(@RequestParam(defaultValue = "") String query) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(search.search(query));
	}

}
