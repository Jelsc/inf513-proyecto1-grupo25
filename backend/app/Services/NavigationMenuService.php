<?php

namespace App\Services;

use App\Models\NavigationItem;
use App\Models\User;

class NavigationMenuService
{
    private const ROUTES = ['portal', 'news-admin', 'catalog', 'research-extension', 'users', 'reports'];

    public function forRole(?User $user): array
    {
        $role = $user !== null && $user->is_active ? $user->role : 'visitor';

        return NavigationItem::query()
            ->where('is_visible', true)
            ->whereIn('route_key', self::ROUTES)
            ->orderBy('sort_order')
            ->get()
            ->filter(fn (NavigationItem $item): bool => in_array($role, $item->roles ?? [], true))
            ->map(fn (NavigationItem $item): array => [
                'route_key' => $item->route_key,
                'label' => $item->label,
                'sort_order' => $item->sort_order,
            ])
            ->values()
            ->all();
    }
}
