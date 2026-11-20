<?php

namespace App\Models;

use Illuminate\Database\Eloquent\Attributes\Fillable;
use Illuminate\Database\Eloquent\Model;

#[Fillable(['route_key', 'label', 'roles', 'sort_order', 'is_visible'])]
class NavigationItem extends Model
{
    protected function casts(): array
    {
        return ['roles' => 'array', 'is_visible' => 'boolean'];
    }
}
