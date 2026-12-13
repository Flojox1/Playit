#!/bin/sh
# app.html -> index.html
{ printf '<!doctype html>\n<html lang="tr">\n<head>\n<meta charset="utf-8">\n<meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">\n<meta name="theme-color" content="#0a0a0d">\n<link rel="manifest" href="manifest.webmanifest">\n<link rel="icon" href="icon-192.png">\n</head>\n<body>\n'; cat app.html; printf '</body>\n</html>\n'; } > index.html
