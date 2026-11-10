package com.bf.recipe.versioned;

import com.bf.common.exception.BadRequestException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.time.Instant;
import java.util.*;

/** Configuration validation only. Stock consumption stops at a stocked semi-finished ingredient. */
@Service @RequiredArgsConstructor
public class ProductionRecipeGraph {
    private final VersionedRecipeRepository recipes;
    private final RecipeLineRepository lines;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;
    public void lockAndValidate(UUID tenant, UUID root, List<RecipeLine> proposed, Instant at) {
        jdbc.queryForObject("select pg_advisory_xact_lock(hashtextextended(?,0))",Object.class,"production-graph:"+tenant);
        validate(tenant,root,proposed,at);
    }
    public void validate(UUID tenant, UUID root, List<RecipeLine> proposed, Instant at) {
        var published=recipes.findByTenantIdAndOwnerTypeAndStatus(tenant,RecipeOwnerType.INGREDIENT,"ACTIVE");
        Instant until=published.stream().filter(r->r.getOwnerId().equals(root)&&r.getEffectiveFrom().isAfter(at))
                .map(Recipe::getEffectiveFrom).min(Instant::compareTo).orElse(Instant.MAX);
        var times=new TreeSet<Instant>(); times.add(at);
        published.stream().map(Recipe::getEffectiveFrom).filter(t->t.isAfter(at)&&t.isBefore(until)).forEach(times::add);
        for(var time:times) walk(tenant, root, root, proposed, time, new HashSet<>(), 1);
    }
    private void walk(UUID tenant, UUID id, UUID root, List<RecipeLine> proposed, Instant at, Set<UUID> path, int depth) {
        if (!path.add(id)) throw new BadRequestException("Production recipe cycle detected");
        if (depth>3) throw new BadRequestException("Production recipe depth exceeds 3");
        var children=id.equals(root)?proposed:recipes
                .findFirstByTenantIdAndOwnerTypeAndOwnerIdAndStatusAndEffectiveFromLessThanEqualOrderByEffectiveFromDescVersionDesc(
                        tenant,RecipeOwnerType.INGREDIENT,id,"ACTIVE",at)
                .map(r->lines.findByTenantIdAndRecipeIdOrderByIngredientId(tenant,r.getRecipeId())).orElse(List.of());
        for(var line:children) {
            if("SEMI_FINISHED".equals(line.getIngredientKind())) walk(tenant,line.getIngredientId(),root,proposed,at,path,depth+1);
        }
        path.remove(id);
    }
}
