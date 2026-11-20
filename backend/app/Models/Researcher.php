<?php

namespace App\Models;

use Illuminate\Database\Eloquent\Attributes\Fillable;
use Illuminate\Database\Eloquent\Model;
use Illuminate\Database\Eloquent\Relations\BelongsToMany;

#[Fillable(['name', 'career_unit'])]
class Researcher extends Model
{
    public function projects(): BelongsToMany
    {
        return $this->belongsToMany(ResearchProject::class, 'research_project_researchers')
            ->withPivot('position')
            ->orderBy('research_project_researchers.position');
    }
}
