package arch.fixture.api;

import arch.fixture.fakedomain.FakeDomainException;
import arch.fixture.fakedomain.FakeDomainRole;
import java.util.List;

@FakeController
public final class SampleApiController {

    public record NestedResponse(String name, List<FakeDomainRole> roles) {
    }

    public static final class CyclicResponse {
        public CyclicResponse next;
        public FakeDomainRole role;
    }

    public FakeDomainRole directLeak() {
        return FakeDomainRole.ADMIN;
    }

    public List<FakeDomainRole> genericLeak() {
        return List.of(FakeDomainRole.DEALER);
    }

    public NestedResponse nestedFieldLeak() {
        return new NestedResponse("ok", List.of(FakeDomainRole.ADMIN));
    }

    public CyclicResponse cyclicNestedLeak() {
        return new CyclicResponse();
    }

    public String cleanWithThrows() throws FakeDomainException {
        return "ok";
    }

    FakeDomainRole packagePrivateHelper() {
        return FakeDomainRole.ADMIN;
    }
}
