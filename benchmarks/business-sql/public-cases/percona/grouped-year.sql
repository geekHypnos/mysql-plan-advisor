SELECT route_code, COUNT(*) FROM trips WHERE YEAR(trip_day)=2021 GROUP BY route_code
