package com.pg85.otg.customobjects.bo4.bo4function;

import com.pg85.otg.OTG;
import com.pg85.otg.common.LocalWorld;
import com.pg85.otg.customobjects.bo4.BO4Config;
import com.pg85.otg.customobjects.bofunctions.BranchFunction;
import com.pg85.otg.customobjects.structures.CustomStructureCoordinate;
import com.pg85.otg.customobjects.structures.bo4.BO4CustomStructureCoordinate;
import com.pg85.otg.exception.InvalidConfigException;
import com.pg85.otg.logging.LogMarker;
import com.pg85.otg.util.bo3.Rotation;
import com.pg85.otg.util.helpers.StreamHelper;
import com.pg85.otg.util.helpers.StringHelper;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.util.*;

/**
 * Represents the Branch(..) function in the BO3 files.
 *
 */
public class BO4BranchFunction extends BranchFunction<BO4Config>
{
    ArrayList<BO4BranchNode> branchesOTGPlus;
    String branchGroup = "";
    boolean isRequiredBranch = false;

    /** Warms branch BO4 files into the global object cache outside any plot lock. */
    public void prewarmBranches(com.pg85.otg.common.LocalWorld world, int maxDepth, java.util.Set<String> visited, int[] budget) {
        if (world == null || maxDepth <= 0 || this.branchesOTGPlus == null || budget[0] <= 0) {
            return;
        }
        for (BO4BranchNode node : this.branchesOTGPlus) {
            if (budget[0] <= 0) {
                return;
            }
            if (node == null || node.customObjectName == null || !visited.add(node.customObjectName)) {
                continue;
            }
            budget[0]--;
            try {
                com.pg85.otg.customobjects.structures.StructuredCustomObject obj = node.getCustomObject(false, world);
                if (obj instanceof com.pg85.otg.customobjects.bo4.BO4 && maxDepth > 1) {
                    com.pg85.otg.customobjects.structures.Branch[] sub = ((com.pg85.otg.customobjects.bo4.BO4) obj).getBranches();
                    if (sub != null) {
                        for (com.pg85.otg.customobjects.structures.Branch b : sub) {
                            if (b instanceof BO4BranchFunction) {
                                ((BO4BranchFunction) b).prewarmBranches(world, maxDepth - 1, visited, budget);
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
    }
   
    public BO4BranchFunction rotate(Rotation rotation)
    {
    	BO4BranchFunction rotatedBranch = new BO4BranchFunction();

    	rotatedBranch.x(x());
    	rotatedBranch.y(y());
    	rotatedBranch.z(z());

        rotatedBranch.totalChance = totalChance;
        rotatedBranch.totalChanceSet = totalChanceSet;

        rotatedBranch.branchGroup = branchGroup;
        rotatedBranch.isRequiredBranch = isRequiredBranch;

        rotatedBranch.branchesOTGPlus = branchesOTGPlus; // TODO: Make sure this won't cause problems

        int newX = rotatedBranch.x();
        int newZ = rotatedBranch.z();

    	for(int i = 0; i < rotation.getRotationId(); i++)
    	{
            newX = rotatedBranch.z();
            newZ = -rotatedBranch.x();

            rotatedBranch.x(newX);
            rotatedBranch.y(rotatedBranch.y());
            rotatedBranch.z(newZ);

            ArrayList<BO4BranchNode> rotatedBranchBranches = new ArrayList<BO4BranchNode>();
            for (BO4BranchNode holder : rotatedBranch.branchesOTGPlus)
            {
            	rotatedBranchBranches.add(new BO4BranchNode(holder.branchDepth, holder.isRequiredBranch, holder.isWeightedBranch, holder.getRotation().next(rotation), holder.getChance(), holder.getCustomObject(false, null), holder.customObjectName, holder.branchGroup));
            }
            rotatedBranch.branchesOTGPlus = rotatedBranchBranches;
    	}

        return rotatedBranch;
    }

    @Override
    public void load(BO4Config holder, List<String> args) throws InvalidConfigException
    {
        branchesOTGPlus = new ArrayList<BO4BranchNode>();
        readArgs(args, false);
    }

    @Override
    protected double readArgs(List<String> args, boolean accumulateChances) throws InvalidConfigException
    {
        double cumulativeChance = 0;
		// assureSize only returns false if size() < size
		assureSize(8, args);

        readXYZ(args, 0);
        isRequiredBranch = readBoolean(args.get(3));

        int i;
        // This for loop allows multiple branches to be defined in a single Branch(x,x,x,x,etc) line in a BO3 file.
        for (i = 4; i < args.size() - 3; i += 4)
        {
            double branchChance = readDouble(args.get(i + 2), 0, Double.MAX_VALUE);
        	if(isRequiredBranch && args.size() > 9)
        	{
        		if(OTG.getPluginConfig().spawnLog)
        		{
        			String branchString = "";
        			for(String arg : args)
        			{
        				branchString += ", " + arg;
        			}
        			OTG.log(LogMarker.WARN, "isRequired:true branches cannot have multiple BO3's with a rarity, only one BO3 per isRequired:true branch is allowed and the branch automatically has a 100% chance to spawn. Using only the first BO3 for branch: Branch(" + branchString.substring(0, branchString.length()  - 1) + ")");
        		}
        		branchesOTGPlus.add(new BO4BranchNode(readInt(args.get(i + 3), -32, 32), isRequiredBranch, false, Rotation.getRotation(args.get(i + 1)), 100.0, null, args.get(i), null));
        		break;
        	} else {
	            branchesOTGPlus.add(new BO4BranchNode(readInt(args.get(i + 3), -32, 32), isRequiredBranch, false, Rotation.getRotation(args.get(i + 1)), branchChance, null, args.get(i), null));
        	}
        }
        if(!isRequiredBranch)
        {
	        if (i < args.size())
	        {
	        	String totalChanceOrBranchGroup = args.get(i);
	        	if(totalChanceOrBranchGroup != null && totalChanceOrBranchGroup.length() > 0)
	        	{
	        		try
	        		{
	        			Double.parseDouble(totalChanceOrBranchGroup);
			        	totalChanceSet = true;
			            totalChance = readDouble(args.get(i), 0, Double.MAX_VALUE);
			            i++;
	        		}
	        		catch(NumberFormatException ex) { }
	        	}
	        }
        }
        if (i < args.size())
        {
        	String totalChanceOrBranchGroup = args.get(i);
        	if(totalChanceOrBranchGroup != null && totalChanceOrBranchGroup.length() > 0)
        	{
        		branchGroup = args.get(i);

        		for(BO4BranchNode branch : branchesOTGPlus)
        		{
        			branch.branchGroup = branchGroup;
        		}
        	}
        }
    	return cumulativeChance;
    }
    
    @Override
    public String makeString()
    {
        StringBuilder output = new StringBuilder(getConfigName())
            .append('(')
            .append(x()).append(',')
            .append(y()).append(',')
            .append(z()).append(',');

    	output.append(isRequiredBranch);
        for (Iterator<BO4BranchNode> it = branchesOTGPlus.iterator(); it.hasNext();)
        {
            output.append(it.next().toBranchString());
        }
        if (totalChanceSet)
        {
            output.append(',').append(totalChance);
        }
        if(branchGroup != null && branchGroup.trim().length() > 0)
        {
        	output.append(',').append(branchGroup);
        }
        return output.append(')').toString();
    }

    /**
     * This method iterates all the possible branches in this branchFunction object
     * and uses a random number and the branch's spawn chance to check if the branch
     * should spawn. Returns null if no branch passes the check.
     */
    @Override
    public CustomStructureCoordinate toCustomObjectCoordinate(LocalWorld world, Random random, Rotation rotation, int x, int y, int z, String startBO3Name)
    {
        for (Iterator<BO4BranchNode> it = branchesOTGPlus.iterator(); it.hasNext();)
        {
            BO4BranchNode branch = it.next();

            double randomChance = random.nextDouble() * totalChance;
            if (randomChance <= branch.getChance())
            {
                BO4CustomStructureCoordinate rotatedCoords = BO4CustomStructureCoordinate.getRotatedCoord(this.x(), this.y(), this.z(), rotation);
                return new BO4CustomStructureCoordinate(world, branch.getCustomObject(false, world), branch.customObjectName, branch.getRotation().next(rotation), x + rotatedCoords.getX(), (short)(y + rotatedCoords.getY()), z + rotatedCoords.getZ(), branch.branchDepth, branch.isRequiredBranch, branch.isWeightedBranch, branch.branchGroup);
            }
        }
        return null;
    }    
    
    @Override
    public Class<BO4Config> getHolderType()
    {
        return BO4Config.class;
    }
    
    public void writeToStream(DataOutput stream) throws IOException
    {
        StreamHelper.writeStringToStream(stream, makeString());
    }
    
    public static BO4BranchFunction fromStream(BO4Config holder, DataInput in) throws IOException, InvalidConfigException
    {
    	BO4BranchFunction branchFunction = new BO4BranchFunction();    	
        String configFunctionString = StreamHelper.readStringFromStream(in);
        int bracketIndex = configFunctionString.indexOf('(');
        String parameters = configFunctionString.substring(bracketIndex + 1, configFunctionString.length() - 1);
        List<String> args = StringHelper.readCommaSeperatedString(parameters);        
		branchFunction.load(holder, args);
    	return branchFunction;
    }
}
