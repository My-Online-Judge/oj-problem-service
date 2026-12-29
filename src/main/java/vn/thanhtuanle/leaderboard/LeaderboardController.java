package vn.thanhtuanle.leaderboard;

import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.thanhtuanle.common.constant.Routes;
import vn.thanhtuanle.oj.common.web.payload.ApiResponse;

import java.util.List;

@RestController
@RequestMapping(Routes.LEADERBOARD)
@RequiredArgsConstructor
public class LeaderboardController {

    private final LeaderboardService leaderboard;

    @GetMapping
    @Operation(summary = "Users by public problems solved, most first (at most a minute old)")
    public ApiResponse<List<LeaderboardRow>> page(@RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.success(leaderboard.page(page, size));
    }
}
