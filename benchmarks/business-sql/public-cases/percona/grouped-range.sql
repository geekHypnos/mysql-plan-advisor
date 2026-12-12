SELECT route_code, COUNT(*) FROM trips WHERE trip_day >= '2021-01-01' AND trip_day < '2022-01-01' GROUP BY route_code
