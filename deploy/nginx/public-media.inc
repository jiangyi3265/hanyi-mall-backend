# Include in the HTTPS storefront server, above the general static extension rule.
location ~* "^/media-preview/(?:320|720|1280)/(?<public_photo>[0-9]{4}/[0-9]{2}/[0-9]{2}/[^/;?#]+\.(?:png|jpe?g|webp))\.webp$" {
    root /var/cache/hanyi-public-media;
    if (!-f /srv/yanzhiyaji/uploads/upload/$public_photo) { return 404; }
    try_files $uri @hanyi_pending_photo;
    expires 7d;
}
location @hanyi_pending_photo {
    # A newly published PNG can use the existing thumbnail while WebP is being prepared.
    rewrite "(?i)^/media-preview/(?:320|720)/(.+\.png)\.webp$" /app/storefront-cover/$1 last;
    rewrite "^/media-preview/(?:320|720|1280)/(.+)\.webp$" /profile/upload/$1 last;
    return 404;
}
location ~* "^/media-preview/video/(?<public_clip>(?:[0-9]{4}/[0-9]{2}/[0-9]{2}/[^/;?#]+|presentations/[0-9]{4}/[0-9]{2}/[0-9]{2}/[0-9a-f]{32})\.mp4)$" {
    root /var/cache/hanyi-public-media;
    if (!-f /srv/yanzhiyaji/uploads/upload/$public_clip) { return 404; }
    try_files $uri @hanyi_public_clip;
    expires 7d;
}
location @hanyi_public_clip {
    root /srv/yanzhiyaji/uploads/upload;
    disable_symlinks on from=/srv/yanzhiyaji/uploads/upload;
    try_files /$public_clip =404;
    expires 5m;
}
location /media-preview/ { return 404; }
