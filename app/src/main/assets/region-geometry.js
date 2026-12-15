// Great-circle distance from region center along each minor arc. Inputs are ordered [lat,lng].
function regionGeometryInside(center, radiusMeters, coords) {
    if (!Array.isArray(coords) || coords.length < 2 || !Number.isFinite(radiusMeters) || radiusMeters <= 0) return false;
    var rad = Math.PI / 180;
    function unit(p) {
        if (!p || p.length !== 2 || !p.every(Number.isFinite) || Math.abs(p[0]) > 90 || Math.abs(p[1]) > 180) return null;
        var lat=p[0]*rad, lng=p[1]*rad, c=Math.cos(lat);
        return [c*Math.cos(lng),c*Math.sin(lng),Math.sin(lat)];
    }
    function dot(a,b){return a[0]*b[0]+a[1]*b[1]+a[2]*b[2];}
    function cross(a,b){return [a[1]*b[2]-a[2]*b[1],a[2]*b[0]-a[0]*b[2],a[0]*b[1]-a[1]*b[0]];}
    function length(a){return Math.hypot(a[0],a[1],a[2]);}
    function distance(a,b){return Math.atan2(length(cross(a,b)),dot(a,b))*6371008.8;}
    var origin=unit(center), previous=null;
    if (!origin) return false;
    for (var i=0; i<coords.length; i++) {
        var v=unit(coords[i]);
        if (!v || distance(origin,v)>radiusMeters) return false;
        if (previous) {
            var n=cross(previous,v), ln=length(n), d=dot(previous,v);
            if (ln < 1e-14 && d < 0) return false; // An antipodal pair does not define one path.
            if (ln >= 1e-14) {
                var tangent=cross(n,previous).map(function(x){return x/ln;});
                var a=dot(origin,previous), b=dot(origin,tangent);
                var turn=Math.atan2(b,a)+Math.PI;
                if (turn>0 && turn<Math.atan2(ln,d)) {
                    var farthest=previous.map(function(x,j){return Math.cos(turn)*x+Math.sin(turn)*tangent[j];});
                    if (distance(origin,farthest)>radiusMeters) return false;
                }
            }
        }
        previous=v;
    }
    return true;
}
